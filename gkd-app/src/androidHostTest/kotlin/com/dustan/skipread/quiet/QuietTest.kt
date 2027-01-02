package com.dustan.skipread.quiet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import li.gkd.app.ui.settings.CarrierQuietCustomUi
import li.gkd.app.ui.settings.CarrierQuietCustomHint
import li.gkd.app.ui.settings.carrierQuietCustomHint
import li.gkd.app.ui.settings.CarrierQuietTargetState
import li.gkd.app.ui.settings.carrierQuietVisibleTargets
import li.gkd.app.ui.settings.CarrierQuietTargetUi
import li.gkd.app.backup.QuietBackup
import li.gkd.app.ui.settings.CarrierQuietUiSnapshot
import li.gkd.app.ui.settings.carrierQuietUnverifiedNamesText
import li.gkd.app.ui.settings.CarrierQuietAttentionSubtitle
import li.gkd.app.ui.settings.carrierQuietAttentionSubtitle

/**
 * Carrier-quiet core tests, ported from DQuiet and adapted to the
 * known carrier packages. Covers the engine round trip, parsers,
 * command allow-list, config parsing, status derivation, the
 * seven-package allow-list in both places (config file and the
 * validator constant the command service also checks against),
 * installed-only
 * rendering logic and the system-identity skip.
 */
class QuietTest {

    private class FakeRecords : PermissionRecords {
        val map = mutableMapOf<String, Set<String>>()
        val networking = mutableMapOf<String, NetworkingState>()
        override fun get(packageName: String): Set<String>? = map[packageName]
        override fun putIfAbsent(
            packageName: String,
            granted: Set<String>,
        ): Set<String> = map.getOrPut(packageName) { granted }
        override fun clear(packageName: String) {
            map.remove(packageName)
        }
        override fun getNetworking(
            packageName: String,
        ): NetworkingState? = networking[packageName]
        override fun putNetworkingIfAbsent(
            packageName: String,
            state: NetworkingState,
        ): NetworkingState = networking.getOrPut(packageName) { state }
        override fun clearNetworking(packageName: String) {
            networking.remove(packageName)
        }
        val enabled = mutableMapOf<String, Boolean>()
        override fun getEnabled(packageName: String): Boolean? =
            enabled[packageName]
        override fun putEnabledIfAbsent(
            packageName: String,
            enabled: Boolean,
        ): Boolean = this.enabled.getOrPut(packageName) { enabled }
        override fun clearEnabled(packageName: String) {
            enabled.remove(packageName)
        }
    }

    private class FakeDevice {
        val commands = mutableListOf<List<String>>()
        var chainEnabled = false
        val networking = mutableMapOf<String, Boolean>()
        val granted = mutableMapOf<String, MutableSet<String>>()
        val running = mutableSetOf<String>()
        val stopped = mutableSetOf<String>()
        val disabled = mutableSetOf<String>()
        val failOn = mutableSetOf<List<String>>()

        /** ROM whose dumpsys has no stopped flag at all. */
        var omitStoppedFlag = false

        fun executor(): CommandExecutor = CommandExecutor { command ->
            commands += command
            if (command in failOn) {
                return@CommandExecutor CommandResult(
                    1, "", "SecurityException: blocked by system",
                )
            }
            when {
                command == listOf(
                    "cmd", "connectivity", "set-chain3-enabled", "true",
                ) -> {
                    chainEnabled = true
                    CommandResult(0, "", "")
                }
                command == listOf(
                    "cmd", "connectivity", "get-chain3-enabled",
                ) -> CommandResult(
                    0,
                    if (chainEnabled) "chain:enabled" else "chain:disabled",
                    "",
                )
                command == listOf(
                    "cmd", "connectivity", "set-chain3-enabled", "false",
                ) -> {
                    chainEnabled = false
                    CommandResult(0, "", "")
                }
                command.size == 7 &&
                    command[2] == "set-stopped-state" -> {
                    if (command[6] == "false") {
                        stopped.remove(command[5])
                    } else {
                        stopped += command[5]
                    }
                    CommandResult(0, "", "")
                }
                command.size == 5 &&
                    command[2] == "set-stopped-state" -> {
                    if (command[4] == "false") {
                        stopped.remove(command[3])
                    } else {
                        stopped += command[3]
                    }
                    CommandResult(0, "", "")
                }
                command[0] == "pm" && command[1] == "enable" -> {
                    stopped.remove(command[4])
                    disabled.remove(command[4])
                    CommandResult(0, "", "")
                }
                command[0] == "pm" && command[1] == "disable" -> {
                    disabled += command[4]
                    CommandResult(0, "", "")
                }
                command.size == 5 &&
                    command[2] == "set-package-networking-enabled" -> {
                    networking[command[4]] = command[3] == "true"
                    CommandResult(0, "", "")
                }
                command.size == 4 &&
                    command[2] == "get-package-networking-enabled" -> {
                    val enabled = networking[command[3]] ?: true
                    CommandResult(
                        0,
                        "${command[3]}:${if (enabled) "allow" else "deny"}",
                        "",
                    )
                }
                command[0] == "pm" && command[1] == "revoke" -> {
                    granted[command[4]]?.remove(command[5])
                    CommandResult(0, "", "")
                }
                command[0] == "pm" && command[1] == "grant" -> {
                    // Android refuses background location while no
                    // foreground location permission is granted.
                    val bg =
                        "android.permission.ACCESS_BACKGROUND_LOCATION"
                    val fg = granted[command[4]].orEmpty().any {
                        it.endsWith("ACCESS_FINE_LOCATION") ||
                            it.endsWith("ACCESS_COARSE_LOCATION")
                    }
                    if (command[5] == bg && !fg) {
                        CommandResult(
                            1, "",
                            "SecurityException: background location " +
                                "needs foreground first",
                        )
                    } else {
                        granted.getOrPut(command[4]) { mutableSetOf() }
                            .add(command[5])
                        CommandResult(0, "", "")
                    }
                }
                command[0] == "am" -> {
                    running.remove(command[4])
                    stopped += command[4]
                    CommandResult(0, "", "")
                }
                command[0] == "pidof" -> {
                    if (command[1] in running) {
                        CommandResult(0, "4321", "")
                    } else {
                        CommandResult(1, "", "")
                    }
                }
                command[0] == "dumpsys" -> {
                    val pkg = command[2]
                    val lines = QuietPermissions.TARGET.joinToString("\n") {
                        "    $it: granted=${granted[pkg]?.contains(it) == true}, flags=[ ]"
                    }
                    CommandResult(
                        0,
                        "Package [$pkg]:\n  User 0: installed=true " +
                            "enabled=${if (pkg in disabled) 2 else 0} " +
                            (if (omitStoppedFlag) {
                                "\n"
                            } else {
                                "stopped=${pkg in stopped}\n"
                            }) +
                            "    runtime permissions:\n$lines\n",
                        "",
                    )
                }
                else -> CommandResult(1, "", "unknown command")
            }
        }
    }

    private val app = SelectedApp(
        packageName = "com.vivo.devicereg",
        label = "移动/电信组件",
        requestedPermissions = setOf(
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.SEND_SMS",
        ),
    )

    private val other = SelectedApp(
        packageName = "com.mobiletools.systemhelper",
        label = "联通组件",
        requestedPermissions = setOf("android.permission.SEND_SMS"),
    )

    @Test
    fun silenceThenRestoreRoundTrip() {
        val device = FakeDevice()
        device.granted[app.packageName] =
            mutableSetOf("android.permission.ACCESS_FINE_LOCATION")
        device.running += app.packageName
        val records = FakeRecords()
        val engine = QuietEngine(device.executor(), records)

        val silenced = engine.silence(listOf(app))
        assertEquals(true, silenced.chainEnabled)
        assertEquals(false, device.networking[app.packageName])
        assertTrue(device.granted[app.packageName]!!.isEmpty())
        assertFalse(app.packageName in device.running)
        assertEquals(
            setOf("android.permission.ACCESS_FINE_LOCATION"),
            records.get(app.packageName),
        )
        assertFalse(
            device.commands.any {
                it.contains("android.permission.ACCESS_COARSE_LOCATION") &&
                    it[0] == "pm"
            },
        )
        assertEquals(NetworkingState.DENY, silenced.states[0].networking)
        assertEquals(emptyList<Int>(), silenced.states[0].runningPids)
        assertEquals(
            QuietStatus.SILENCED, quietStatus(silenced.states[0]),
        )

        // Repeat silence must not overwrite the original record.
        engine.silence(listOf(app))
        assertEquals(
            setOf("android.permission.ACCESS_FINE_LOCATION"),
            records.get(app.packageName),
        )

        val restored = engine.restore(listOf(app))
        assertEquals(true, device.networking[app.packageName])
        assertEquals(
            setOf("android.permission.ACCESS_FINE_LOCATION"),
            device.granted[app.packageName],
        )
        assertNull(records.get(app.packageName))
        assertEquals(NetworkingState.ALLOW, restored.states[0].networking)
        // Restore clears the force-stop stopped state too.
        assertFalse(app.packageName in device.stopped)
        assertEquals(false, restored.states[0].stopped)
        assertEquals(0, restored.failedSteps)
        // Restore never turns the master switch off.
        assertFalse(
            device.commands.any {
                it == listOf(
                    "cmd", "connectivity", "set-chain3-enabled", "false",
                )
            },
        )
        assertTrue(device.chainEnabled)
    }

    @Test
    fun oneFailureDoesNotStopTheRest() {
        val device = FakeDevice()
        device.granted[app.packageName] =
            mutableSetOf("android.permission.SEND_SMS")
        device.granted[other.packageName] =
            mutableSetOf("android.permission.SEND_SMS")
        device.failOn += listOf(
            "cmd", "connectivity", "set-package-networking-enabled",
            "false", app.packageName,
        )
        val engine = QuietEngine(device.executor(), FakeRecords())

        val report = engine.silence(listOf(app, other))
        assertEquals(false, device.networking[other.packageName])
        assertTrue(device.granted[other.packageName]!!.isEmpty())
        val failed = report.steps.filter { !it.success }
        assertEquals(1, failed.size)
        assertTrue(failed[0].detail.contains("blocked by system"))
    }

    @Test
    fun unreadableOriginalStateSkipsPackage() {
        val device = FakeDevice()
        device.failOn += listOf("dumpsys", "package", app.packageName)
        val records = FakeRecords()
        val engine = QuietEngine(device.executor(), records)

        val report = engine.silence(listOf(app))
        assertNull(records.get(app.packageName))
        assertFalse(
            device.commands.any { it[0] == "pm" && it[1] == "revoke" },
        )
        assertTrue(report.steps.any { !it.success })
    }

    @Test
    fun restoreWithoutRecordSendsNoCommands() {
        // No record proves we never restricted it: restore
        // must not reopen networking the user restricted
        // themselves, undo their force-stop, grant anything,
        // or guess-enable it. Only read-back commands may run.
        val device = FakeDevice()
        device.networking[app.packageName] = false
        device.stopped += app.packageName
        val engine = QuietEngine(device.executor(), FakeRecords())

        val report = engine.restore(listOf(app))
        assertEquals(false, device.networking[app.packageName])
        assertTrue(app.packageName in device.stopped)
        assertFalse(
            device.commands.any {
                it.contains("set-package-networking-enabled") ||
                    it.contains("set-stopped-state") ||
                    (it[0] == "pm" && it[1] in
                        setOf("grant", "enable", "disable"))
            },
        )
        assertTrue(
            report.steps.any {
                it.action == "恢复检查" && it.success
            },
        )
    }

    @Test
    fun originallyDisabledComponentStaysDisabledAfterRestore() {
        val device = FakeDevice()
        val disabledApp = app.copy(applicationEnabled = false)
        device.disabled += app.packageName
        device.granted[app.packageName] =
            mutableSetOf("android.permission.ACCESS_FINE_LOCATION")
        val records = FakeRecords()
        val engine = QuietEngine(device.executor(), records)

        engine.silence(listOf(disabledApp))
        assertEquals(false, records.getEnabled(app.packageName))
        // Repeat silence never overwrites the original state.
        engine.silence(listOf(app.copy(applicationEnabled = true)))
        assertEquals(false, records.getEnabled(app.packageName))

        device.commands.clear()
        val restored = engine.restore(listOf(disabledApp))
        assertFalse(
            device.commands.any {
                it[0] == "pm" && it[1] == "enable"
            },
        )
        assertTrue(
            device.commands.any {
                it == listOf(
                    "pm", "disable", "--user", "0", app.packageName,
                )
            },
        )
        assertTrue(app.packageName in device.disabled)
        assertEquals(2, restored.states[0].enabledSetting)
        assertNull(records.getEnabled(app.packageName))
        assertEquals(0, restored.failedSteps)
    }

    @Test
    fun originallyEnabledComponentMayPmEnableOnRestore() {
        val device = FakeDevice()
        val records = FakeRecords()
        val engine = QuietEngine(device.executor(), records)
        engine.silence(listOf(app))
        assertEquals(true, records.getEnabled(app.packageName))
        device.commands.clear()
        engine.restore(listOf(app))
        assertTrue(
            device.commands.any {
                it == listOf(
                    "pm", "enable", "--user", "0", app.packageName,
                )
            },
        )
        assertFalse(
            device.commands.any {
                it[0] == "pm" && it[1] == "disable"
            },
        )
        assertNull(records.getEnabled(app.packageName))
    }

    @Test
    fun parsersReadRealState() {
        assertEquals(true, QuietParsers.parseChainEnabled("chain:enabled\n"))
        assertEquals(false, QuietParsers.parseChainEnabled("chain:disabled"))
        assertNull(QuietParsers.parseChainEnabled("something else"))
        assertEquals(
            NetworkingState.DENY,
            QuietParsers.parseNetworking(
                "com.vivo.devicereg:deny\n", "com.vivo.devicereg",
            ),
        )
        assertEquals(
            NetworkingState.UNKNOWN,
            QuietParsers.parseNetworking("garbage", "com.vivo.devicereg"),
        )
        assertEquals(
            listOf(1234, 5678),
            QuietParsers.parsePidof(CommandResult(0, "1234 5678\n", "")),
        )
        assertEquals(
            emptyList<Int>(),
            QuietParsers.parsePidof(CommandResult(1, "", "")),
        )
        assertNull(
            QuietParsers.parsePidof(
                CommandResult(1, "", "pidof: bad option"),
            ),
        )
        // Exit code 0 with an exception in the output is still failure.
        assertFalse(
            CommandResult(0, "java.lang.SecurityException: nope", "")
                .succeeded,
        )
    }

    @Test
    fun user0PermissionsOnly() {
        val dumpsys = """
            Package [com.vivo.devicereg]:
              User 0: installed=true
                runtime permissions:
                  android.permission.ACCESS_FINE_LOCATION: granted=true, flags=[ ]
                  android.permission.SEND_SMS: granted=false, flags=[ ]
              User 10: installed=true
                runtime permissions:
                  android.permission.ACCESS_FINE_LOCATION: granted=false, flags=[ ]
                  android.permission.SEND_SMS: granted=true, flags=[ ]
        """.trimIndent()
        val map = QuietParsers.parseUser0RuntimePermissions(dumpsys)!!
        assertEquals(true, map["android.permission.ACCESS_FINE_LOCATION"])
        assertEquals(false, map["android.permission.SEND_SMS"])
        assertEquals(2, map.size)
        assertNull(
            QuietParsers.parseUser0RuntimePermissions(
                "Package [x]:\n  User 10: a",
            ),
        )
    }

    @Test
    fun validatorAllowsOnlyTheNeededCommands() {
        val pkg = "com.vivo.devicereg"
        assertTrue(
            QuietValidator.isAllowed(
                listOf("cmd", "connectivity", "set-chain3-enabled", "true"),
            ),
        )
        // chain3 off is allowed only as the explicit
        // user-confirmed path; restore itself never sends it
        // (asserted in the round trip above).
        assertTrue(
            QuietValidator.isAllowed(
                listOf("cmd", "connectivity", "set-chain3-enabled", "false"),
            ),
        )
        assertEquals(
            "quiet-chain3-off" to null,
            QuietValidator.operationFor(
                listOf("cmd", "connectivity", "set-chain3-enabled", "false"),
            ),
        )
        // Unstop only for known packages, only user 0, only false.
        assertTrue(
            QuietValidator.isAllowed(
                listOf(
                    "cmd", "package", "set-stopped-state",
                    "--user", "0", pkg, "false",
                ),
            ),
        )
        assertFalse(
            QuietValidator.isAllowed(
                listOf(
                    "cmd", "package", "set-stopped-state",
                    "--user", "0", pkg, "true",
                ),
            ),
        )
        assertFalse(
            QuietValidator.isAllowed(
                listOf(
                    "cmd", "package", "set-stopped-state",
                    "--user", "0", "com.example.other", "false",
                ),
            ),
        )
        assertTrue(
            QuietValidator.isAllowed(
                listOf(
                    "cmd", "connectivity",
                    "set-package-networking-enabled", "false", pkg,
                ),
            ),
        )
        // Other packages are refused, even well-formed ones.
        assertFalse(
            QuietValidator.isAllowed(
                listOf(
                    "cmd", "connectivity",
                    "set-package-networking-enabled", "false",
                    "com.example.other",
                ),
            ),
        )
        assertTrue(
            QuietValidator.isAllowed(
                listOf(
                    "pm", "revoke", "--user", "0", pkg,
                    "android.permission.SEND_SMS",
                ),
            ),
        )
        // Only user 0, only the four target permissions.
        assertFalse(
            QuietValidator.isAllowed(
                listOf(
                    "pm", "revoke", "--user", "10", pkg,
                    "android.permission.SEND_SMS",
                ),
            ),
        )
        assertFalse(
            QuietValidator.isAllowed(
                listOf(
                    "pm", "revoke", "--user", "0", pkg,
                    "android.permission.CAMERA",
                ),
            ),
        )
        assertFalse(
            QuietValidator.isAllowed(listOf("pm", "disable", pkg)),
        )
        assertFalse(QuietValidator.isAllowed(emptyList()))
    }

    @Test
    fun operationMappingMatchesServiceWhitelist() {
        assertEquals(
            "quiet-chain3-on" to null,
            QuietValidator.operationFor(
                listOf("cmd", "connectivity", "set-chain3-enabled", "true"),
            ),
        )
        assertEquals(
            "quiet-revoke-send-sms" to "com.mobiletools.systemhelper",
            QuietValidator.operationFor(
                listOf(
                    "pm", "revoke", "--user", "0",
                    "com.mobiletools.systemhelper",
                    "android.permission.SEND_SMS",
                ),
            ),
        )
        assertNull(
            QuietValidator.operationFor(
                listOf("pm", "disable", "com.vivo.devicereg"),
            ),
        )
    }

    @Test
    fun configShowsDuplicateOnceAndBrokenIsEmpty() {
        val json = """{"targets": [
            {"note": "移动/电信组件", "package": "com.vivo.devicereg"},
            {"note": "重复", "package": "com.vivo.devicereg"},
            {"note": "联通组件", "package": "com.mobiletools.systemhelper"},
            {"note": "不认识", "package": "com.example.other"}
        ]}"""
        val targets = QuietConfig.parse(json)
        assertEquals(2, targets.size)
        assertEquals("com.vivo.devicereg", targets[0].packageName)
        assertEquals("移动/电信组件", targets[0].note)
        assertEquals(
            "com.mobiletools.systemhelper", targets[1].packageName,
        )
        assertFalse(targets[0].unverified)
        assertFalse(targets[1].unverified)
        assertTrue(QuietConfig.parse("not json").isEmpty())
        assertTrue(QuietConfig.parse("").isEmpty())
    }

    @Test
    fun statusDerivation() {
        fun state(
            networking: NetworkingState,
            granted: Boolean?,
            pids: List<Int>?,
        ) = PackageState(
            packageName = "com.vivo.devicereg",
            label = "移动/电信组件",
            networking = networking,
            networkingDetail = "",
            permissions = listOf(
                PermissionState(
                    "android.permission.SEND_SMS", true, granted,
                ),
            ),
            runningPids = pids,
            processDetail = "",
        )
        assertEquals(
            QuietStatus.SILENCED,
            quietStatus(state(NetworkingState.DENY, false, emptyList())),
        )
        assertEquals(
            QuietStatus.PARTIAL,
            quietStatus(state(NetworkingState.DENY, true, listOf(1))),
        )
        assertEquals(
            QuietStatus.NOT_SILENCED,
            quietStatus(state(NetworkingState.ALLOW, true, listOf(1))),
        )
        // Idle component: not running and permissions never
        // granted, networking allowed. That is not 部分成功.
        assertEquals(
            QuietStatus.NOT_SILENCED,
            quietStatus(state(NetworkingState.ALLOW, false, emptyList())),
        )
        assertEquals(
            QuietStatus.NOT_SILENCED,
            quietStatus(state(NetworkingState.ALLOW, true, emptyList())),
        )
        // Denied but still running / permission still on: partial.
        assertEquals(
            QuietStatus.PARTIAL,
            quietStatus(state(NetworkingState.DENY, false, listOf(1))),
        )
        assertEquals(
            QuietStatus.UNKNOWN,
            quietStatus(state(NetworkingState.UNKNOWN, null, null)),
        )
        assertEquals(QuietStatus.UNKNOWN, quietStatus(null))
    }

    @Test
    fun rerunButtonVisibility() {
        // Switch on, installed, none silenced yet (e.g. after reboot).
        assertTrue(quietRerunVisible(true, true, 1, 0))
        // Partial: one of two silenced.
        assertTrue(quietRerunVisible(true, true, 2, 1))
        // All silenced: no button.
        assertFalse(quietRerunVisible(true, true, 2, 2))
        assertFalse(quietRerunVisible(true, true, 1, 1))
        // Switch off, no component, unsupported: no button.
        assertFalse(quietRerunVisible(true, false, 1, 0))
        assertFalse(quietRerunVisible(true, true, 0, 0))
        assertFalse(quietRerunVisible(false, true, 1, 0))

        fun snapshot(
            enabled: Boolean,
            vararg states: CarrierQuietTargetState,
        ) = CarrierQuietUiSnapshot(
            enabled = enabled,
            chainEnabled = true,
            targets = states.mapIndexed { index, state ->
                CarrierQuietTargetUi(
                    packageName = "pkg$index",
                    note = "组件$index",
                    installed =
                        state != CarrierQuietTargetState.NotInstalled,
                    state = state,
                )
            },
        )
        // Unknown after reboot still offers 重新执行.
        assertTrue(
            snapshot(true, CarrierQuietTargetState.Unknown).showRerun,
        )
        assertTrue(
            snapshot(
                true,
                CarrierQuietTargetState.Silenced,
                CarrierQuietTargetState.Partial,
            ).showRerun,
        )
        assertFalse(
            snapshot(
                true,
                CarrierQuietTargetState.Silenced,
                CarrierQuietTargetState.NotInstalled,
            ).showRerun,
        )
        assertFalse(
            snapshot(false, CarrierQuietTargetState.Unknown).showRerun,
        )
        assertFalse(
            snapshot(true, CarrierQuietTargetState.NotInstalled)
                .showRerun,
        )
    }

    @Test
    fun rerunButtonVisibilityCountsCustomOnly() {
        fun custom(
            state: CarrierQuietTargetState,
            enabled: Boolean = true,
            installed: Boolean = true,
            restoreIncomplete: Boolean = false,
            keyRole: Boolean? = false,
        ) = CarrierQuietCustomUi(
            packageName = "com.example.data",
            label = "示例",
            installed = installed,
            enabled = enabled,
            restoreIncomplete = restoreIncomplete,
            keyRole = keyRole,
            state = state,
        )
        fun snapshot(
            enabled: Boolean = false,
            supported: Boolean = true,
            targets: List<CarrierQuietTargetUi> = emptyList(),
            custom: List<CarrierQuietCustomUi> = emptyList(),
        ) = CarrierQuietUiSnapshot(
            supported = supported,
            enabled = enabled,
            chainEnabled = true,
            targets = targets,
            custom = custom,
        )
        // Only a user-added component, master switch off, not
        // silenced yet: 重新执行 must still be offered.
        for (state in listOf(
            CarrierQuietTargetState.NotSilenced,
            CarrierQuietTargetState.Partial,
            CarrierQuietTargetState.Unknown,
        )) {
            assertTrue(
                snapshot(custom = listOf(custom(state))).showRerun,
            )
        }
        // Already silenced, system-skipped, uninstalled,
        // switched off, mid-restore, or unsupported: no button.
        assertFalse(
            snapshot(
                custom = listOf(
                    custom(CarrierQuietTargetState.Silenced),
                ),
            ).showRerun,
        )
        assertFalse(
            snapshot(
                custom = listOf(
                    custom(CarrierQuietTargetState.SystemSkipped),
                ),
            ).showRerun,
        )
        assertFalse(
            snapshot(
                custom = listOf(
                    custom(
                        CarrierQuietTargetState.NotInstalled,
                        installed = false,
                    ),
                ),
            ).showRerun,
        )
        assertFalse(
            snapshot(
                custom = listOf(
                    custom(
                        CarrierQuietTargetState.NotSilenced,
                        enabled = false,
                    ),
                ),
            ).showRerun,
        )
        assertFalse(
            snapshot(
                custom = listOf(
                    custom(
                        CarrierQuietTargetState.NotSilenced,
                        restoreIncomplete = true,
                    ),
                ),
            ).showRerun,
        )
        assertFalse(
            snapshot(
                supported = false,
                custom = listOf(
                    custom(CarrierQuietTargetState.NotSilenced),
                ),
            ).showRerun,
        )
        // Became a key role after adding: the re-run skips it,
        // so it alone never offers the button, whatever its
        // read-back state — and it still does not read as
        // silenced.
        for (state in listOf(
            CarrierQuietTargetState.NotSilenced,
            CarrierQuietTargetState.Partial,
            CarrierQuietTargetState.Unknown,
        )) {
            val keyRoleOnly = snapshot(
                custom = listOf(custom(state, keyRole = true)),
            )
            assertFalse(keyRoleOnly.showRerun)
            assertFalse(keyRoleOnly.displaySilenced)
        }
        // Silenced then became key role: still counts silenced,
        // hint says silenced + will not re-run, no button.
        val silencedKeyRole = snapshot(
            custom = listOf(
                custom(
                    CarrierQuietTargetState.Silenced,
                    keyRole = true,
                ),
            ),
        )
        assertTrue(silencedKeyRole.displaySilenced)
        assertEquals(1, silencedKeyRole.customSilencedCount)
        assertFalse(silencedKeyRole.customAttention)
        assertFalse(silencedKeyRole.showRerun)
        assertEquals(
            CarrierQuietCustomHint.SilencedKeyRole,
            carrierQuietCustomHint(
                custom(
                    CarrierQuietTargetState.Silenced,
                    keyRole = true,
                ),
            ),
        )
        // Unreadable key role: fail closed for re-run, rows keep
        // their real state, one unreadable flag for the banner.
        for (state in listOf(
            CarrierQuietTargetState.Silenced,
            CarrierQuietTargetState.NotSilenced,
            CarrierQuietTargetState.Unknown,
        )) {
            val unreadable = snapshot(
                custom = listOf(custom(state, keyRole = null)),
            )
            assertTrue(unreadable.keyRoleUnreadable)
            assertFalse(unreadable.showRerun)
        }
        assertTrue(
            snapshot(
                custom = listOf(
                    custom(
                        CarrierQuietTargetState.Silenced,
                        keyRole = null,
                    ),
                ),
            ).displaySilenced,
        )
        assertEquals(
            CarrierQuietCustomHint.Silenced,
            carrierQuietCustomHint(
                custom(
                    CarrierQuietTargetState.Silenced,
                    keyRole = null,
                ),
            ),
        )
        // Not silenced + unreadable key role: the row now
        // names the reason inline instead of a bare 未静默.
        assertEquals(
            CarrierQuietCustomHint.KeyRoleUnreadable,
            carrierQuietCustomHint(
                custom(
                    CarrierQuietTargetState.NotSilenced,
                    keyRole = null,
                ),
            ),
        )
        assertEquals(
            CarrierQuietCustomHint.KeyRoleSkipped,
            carrierQuietCustomHint(
                custom(
                    CarrierQuietTargetState.NotSilenced,
                    keyRole = true,
                ),
            ),
        )
        // A key-role row beside a really pending one does not
        // block the button for the pending one.
        assertTrue(
            snapshot(
                custom = listOf(
                    custom(
                        CarrierQuietTargetState.NotSilenced,
                        keyRole = true,
                    ),
                    custom(CarrierQuietTargetState.NotSilenced),
                ),
            ).showRerun,
        )
        // Preset silenced but custom pending, master switch on:
        // still offered. Preset pending with the master switch
        // off but a custom component on (legacy state) also
        // counts as wanted, matching the failed list.
        val presetSilenced = CarrierQuietTargetUi(
            packageName = "pkg0",
            note = "组件0",
            installed = true,
            state = CarrierQuietTargetState.Silenced,
        )
        assertTrue(
            snapshot(
                enabled = true,
                targets = listOf(presetSilenced),
                custom = listOf(
                    custom(CarrierQuietTargetState.NotSilenced),
                ),
            ).showRerun,
        )
        assertTrue(
            snapshot(
                targets = listOf(
                    presetSilenced.copy(
                        state = CarrierQuietTargetState.NotSilenced,
                    ),
                ),
                custom = listOf(
                    custom(CarrierQuietTargetState.Silenced),
                ),
            ).showRerun,
        )
        // Preset pending with the master switch on still offers
        // it even when the only custom row is a key role.
        assertTrue(
            snapshot(
                enabled = true,
                targets = listOf(
                    presetSilenced.copy(
                        state = CarrierQuietTargetState.NotSilenced,
                    ),
                ),
                custom = listOf(
                    custom(
                        CarrierQuietTargetState.NotSilenced,
                        keyRole = true,
                    ),
                ),
            ).showRerun,
        )
        // Pure derivation agrees: custom pending alone is enough,
        // and never overrides unsupported.
        assertTrue(
            quietRerunVisible(
                true, false, 0, 0, 0, customPendingCount = 1,
            ),
        )
        assertFalse(
            quietRerunVisible(
                false, false, 0, 0, 0, customPendingCount = 1,
            ),
        )
        assertFalse(
            quietRerunVisible(
                true, false, 0, 0, 0, customPendingCount = 0,
            ),
        )
    }

    @Test
    fun installUnknownConsumeKeepsConcurrentCallback() {
        // Refresh takes its snapshot, then an install callback
        // for another package lands before the consume: only the
        // snapshot is removed, the new callback stays pending
        // for the next refresh instead of being cleared away.
        val pending = mutableSetOf("pkg.a", "pkg.b")
        val snapshot = pending.toSet()
        pending += "pkg.c"
        quietRemoveConsumedPackages(pending, snapshot)
        assertEquals(setOf("pkg.c"), pending)
        // Consuming a subset leaves the rest untouched.
        val partial = mutableSetOf("pkg.a", "pkg.b")
        quietRemoveConsumedPackages(partial, setOf("pkg.a"))
        assertEquals(setOf("pkg.b"), partial)
    }

    @Test
    fun listenerRegistrationDeduplicatesByReference() {
        // Retrying registration with the same callback instance
        // adds it once; a distinct callback still adds.
        var calls = 0
        val callback: (String, String) -> Unit = { _, _ -> calls++ }
        val other: (String, String) -> Unit = { _, _ -> calls += 10 }
        val listeners = mutableListOf<(String, String) -> Unit>()
        assertTrue(quietAddListenerIfAbsent(listeners, callback))
        assertFalse(quietAddListenerIfAbsent(listeners, callback))
        assertTrue(quietAddListenerIfAbsent(listeners, other))
        assertEquals(2, listeners.size)
        listeners.forEach { it("pkg", "source") }
        assertEquals(11, calls)
    }

    @Test
    fun customSilenceIntentOnlyWhenProvenNotInstalled() {
        // Proven absent: record the switch-on intent.
        assertTrue(
            quietCustomSilenceRecordsIntent(
                QuietPackagePresence.NotInstalled,
            ),
        )
        // Unreadable proves nothing: fail, never record intent.
        // Installed but not silenced here also fails to retry.
        assertFalse(
            quietCustomSilenceRecordsIntent(
                QuietPackagePresence.Unreadable,
            ),
        )
        assertFalse(
            quietCustomSilenceRecordsIntent(
                QuietPackagePresence.Installed,
            ),
        )
    }

    @Test
    fun rerunGateMergesDuplicateTriggers() {
        val gate = QuietRerunGate()
        assertFalse(gate.isRunning)
        // First trigger (binder) wins; a trigger while it runs
        // (e.g. an install landing mid-pass) is not dropped: it
        // marks pending and the finishing run owes one more.
        assertTrue(gate.tryAcquireOrMarkPending())
        assertTrue(gate.isRunning)
        assertFalse(gate.tryAcquireOrMarkPending())
        assertFalse(gate.tryAcquireOrMarkPending())
        assertTrue(gate.releaseAndTakePending())
        assertFalse(gate.isRunning)
        // The owed re-run acquires; no trigger during it, so
        // finishing owes nothing.
        assertTrue(gate.tryAcquireOrMarkPending())
        assertFalse(gate.releaseAndTakePending())
        // After it finishes, a later Shizuku start can run again.
        assertTrue(gate.tryAcquireOrMarkPending())
        assertFalse(gate.releaseAndTakePending())
    }

    @Test
    fun rerunAfterRebootKeepsOriginalPermissionRecord() {
        val device = FakeDevice()
        device.granted[app.packageName] =
            mutableSetOf("android.permission.ACCESS_FINE_LOCATION")
        val records = FakeRecords()
        val engine = QuietEngine(device.executor(), records)

        engine.silence(listOf(app))
        assertEquals(
            setOf("android.permission.ACCESS_FINE_LOCATION"),
            records.get(app.packageName),
        )

        // Reboot undoes the restriction: networking back on, the
        // component runs again and even regains a permission that
        // was never originally granted.
        device.networking[app.packageName] = true
        device.granted[app.packageName] =
            mutableSetOf("android.permission.SEND_SMS")
        device.running += app.packageName

        // 重新执行 silences again but must not overwrite the
        // original record with the post-reboot state.
        val report = engine.silence(listOf(app))
        assertEquals(
            setOf("android.permission.ACCESS_FINE_LOCATION"),
            records.get(app.packageName),
        )
        assertEquals(false, device.networking[app.packageName])
        assertTrue(device.granted[app.packageName]!!.isEmpty())
        assertEquals(
            QuietStatus.SILENCED, quietStatus(report.states[0]),
        )

        // Restore still gives back only the original permission.
        engine.restore(listOf(app))
        assertEquals(
            setOf("android.permission.ACCESS_FINE_LOCATION"),
            device.granted[app.packageName],
        )
    }

    private val expectedPackages = setOf(
        "com.vivo.devicereg",
        "com.mobiletools.systemhelper",
        "com.oppo.ctautoregist",
        "com.coloros.regservice",
        "com.meizu.regservice",
        "com.xiaomi.security.onetrack",
        "com.miui.analytics",
    )

    private fun repoFile(relative: String): File {
        var dir: File? = File(".").absoluteFile
        repeat(8) {
            val candidate = File(dir, relative)
            if (candidate.isFile) return candidate
            dir = dir?.parentFile
        }
        throw AssertionError("cannot locate $relative from ${File(".").absolutePath}")
    }

    @Test
    fun twoPlacesAgreeOnTheSevenPackages() {
        // The real config asset and the validator allow-list must
        // name exactly the same seven packages. The privileged
        // command service checks arguments against the same
        // QuietValidator.TARGET_PACKAGES constant, so these two
        // places agreeing covers the service too.
        val asset = repoFile(
            "gkd-android/src/main/assets/carrier_quiet_targets.json",
        ).readText()
        val configPackages = QuietConfig.parse(asset)
            .map { it.packageName }.toSet()

        assertEquals(expectedPackages, configPackages)
        assertEquals(expectedPackages, QuietValidator.TARGET_PACKAGES)
        assertEquals(configPackages, QuietValidator.TARGET_PACKAGES)

        // System/phone shared-UID packages stay out of both.
        val excluded = listOf(
            "com.xiaomi.registration",
            "com.miui.dmregservice",
            "com.huawei.android.UEInfoCheck",
            "com.huawei.android.AutoRegSms",
            "com.huawei.regservice",
            "com.hihonor.android.UEInfoCheck",
            "com.hihonor.android.AutoRegSms",
            "com.hihonor.regservice",
            // Phone shared UID (Motorola), system shared UID
            // (ColorOS log service, Xiaomi MiSight) and the Nubia
            // component whose identity could not be verified.
            "com.motorola.regservice",
            "com.oplus.olc",
            "com.miui.misightservice",
            "cn.nubia.register",
        )
        for (pkg in excluded) {
            assertFalse(pkg in configPackages)
            assertFalse(pkg in QuietValidator.TARGET_PACKAGES)
            assertFalse(
                QuietValidator.isAllowed(
                    listOf("am", "force-stop", "--user", "0", pkg),
                ),
            )
        }
        // Display names carry brand + carrier; Meizu and both
        // Xiaomi data components are unverified, and the Xiaomi
        // pair sits in the vendor-data group, not carrier.
        val targets = QuietConfig.parse(asset)
        assertEquals(7, targets.size)
        assertEquals(
            listOf(false, false, false, false, true, true, true),
            targets.map { it.unverified },
        )
        assertEquals(
            listOf(
                QuietGroup.CARRIER, QuietGroup.CARRIER,
                QuietGroup.CARRIER, QuietGroup.CARRIER,
                QuietGroup.CARRIER, QuietGroup.VENDOR,
                QuietGroup.VENDOR,
            ),
            targets.map { it.group },
        )
        assertTrue(targets[2].note.contains("OPPO"))
        assertTrue(targets[4].note.contains("魅族"))
        assertTrue(targets[5].note.contains("小米"))
        assertTrue(targets[6].note.contains("小米"))
    }

    @Test
    fun configParsesUnverifiedFlagAfterThePair() {
        val json = """{"targets": [
            {"package": "com.miui.analytics", "note": "小米 Analytics 数据组件", "group": "vendor", "unverified": true},
            {"package": "com.meizu.regservice", "note": "魅族移动组件", "unverified": true},
            {"note": "OPPO/一加/realme 电信组件", "package": "com.oppo.ctautoregist", "unverified": false},
            {"package": "com.meizu.regservice", "note": "重复", "unverified": false},
            {"package": "com.example.other", "note": "不认识", "unverified": true}
        ]}"""
        val targets = QuietConfig.parse(json)
        assertEquals(3, targets.size)
        assertTrue(targets[0].unverified)
        assertEquals(QuietGroup.VENDOR, targets[0].group)
        assertTrue(targets[1].unverified)
        assertEquals(QuietGroup.CARRIER, targets[1].group)
        assertFalse(targets[2].unverified)
        assertEquals("魅族移动组件", targets[1].note)
    }

    @Test
    fun validatorAllowsEachKnownPackage() {
        for (pkg in expectedPackages) {
            assertTrue(
                QuietValidator.isAllowed(
                    listOf("am", "force-stop", "--user", "0", pkg),
                ),
            )
            assertEquals(
                "quiet-force-stop" to pkg,
                QuietValidator.operationFor(
                    listOf("am", "force-stop", "--user", "0", pkg),
                ),
            )
        }
    }

    @Test
    fun systemIdentityDetection() {
        // System-range appIds are skipped.
        assertTrue(isSystemIdentity(0, null))
        assertTrue(isSystemIdentity(1000, null))
        assertTrue(isSystemIdentity(1001, null))
        assertTrue(isSystemIdentity(2000, null))
        assertTrue(isSystemIdentity(9999, null))
        // Critical shared identities are skipped even with a
        // normal-looking uid.
        assertTrue(isSystemIdentity(10092, "android.uid.phone"))
        assertTrue(isSystemIdentity(10186, "android.uid.system"))
        assertTrue(isSystemIdentity(null, "android.uid.phone"))
        // Normal appIds (OPPO samples) are not skipped.
        assertFalse(isSystemIdentity(10092, null))
        assertFalse(isSystemIdentity(10186, null))
        assertFalse(isSystemIdentity(10000, null))
        // Another user's copy of a normal app is not system either.
        assertFalse(isSystemIdentity(110092, null))
        // Its own sharedUserId with a normal appId (Unicom) is fine.
        assertFalse(
            isSystemIdentity(10123, "com.mobiletools.shared"),
        )
        assertFalse(isSystemIdentity(null, null))
    }

    @Test
    fun systemIdentityPackageGetsNoCommands() {
        val device = FakeDevice()
        device.granted[app.packageName] =
            mutableSetOf("android.permission.SEND_SMS")
        val meizu = SelectedApp(
            packageName = "com.meizu.regservice",
            label = "魅族移动组件",
            requestedPermissions =
                setOf("android.permission.SEND_SMS"),
            uid = 1001,
            sharedUserId = "android.uid.phone",
            unverified = true,
        )
        val records = FakeRecords()
        records.putIfAbsent(
            meizu.packageName,
            setOf("android.permission.SEND_SMS"),
        )
        val engine = QuietEngine(device.executor(), records)

        val report = engine.silence(listOf(app, meizu))
        // No command of any kind names the skipped package.
        assertFalse(
            device.commands.any { meizu.packageName in it },
        )
        val skippedState = report.states.first {
            it.packageName == meizu.packageName
        }
        assertTrue(skippedState.systemSkipped)
        assertFalse(
            quietStatus(skippedState) == QuietStatus.SILENCED,
        )
        val counts = quietCounts(report.states)
        assertEquals(1, counts.silenced)
        assertEquals(1, counts.systemSkipped)
        assertEquals(0, counts.notSilenced)

        // Restore also skips it and keeps its original record.
        device.commands.clear()
        engine.restore(listOf(app, meizu))
        assertFalse(
            device.commands.any { meizu.packageName in it },
        )
        assertEquals(
            setOf("android.permission.SEND_SMS"),
            records.get(meizu.packageName),
        )

        // Check sends nothing for it either (chain read only).
        device.commands.clear()
        val checked = engine.check(listOf(meizu))
        assertTrue(
            device.commands.none { meizu.packageName in it },
        )
        assertTrue(checked.states[0].systemSkipped)
        assertEquals(1, quietCounts(checked.states).systemSkipped)
    }

    @Test
    fun onlyInstalledComponentsAreShown() {
        fun ui(
            pkg: String,
            installed: Boolean,
            state: CarrierQuietTargetState,
            unverified: Boolean = false,
        ) = CarrierQuietTargetUi(
            packageName = pkg,
            note = pkg,
            installed = installed,
            unverified = unverified,
            state = state,
        )
        val all = listOf(
            ui(
                "com.vivo.devicereg", true,
                CarrierQuietTargetState.Silenced,
            ),
            ui(
                "com.oppo.ctautoregist", false,
                CarrierQuietTargetState.NotInstalled,
            ),
            ui(
                "com.meizu.regservice", true,
                CarrierQuietTargetState.Unknown,
                unverified = true,
            ),
        )
        val visible = carrierQuietVisibleTargets(all)
        assertEquals(
            listOf("com.vivo.devicereg", "com.meizu.regservice"),
            visible.map { it.packageName },
        )
        // The unverified label follows the component row.
        assertFalse(visible[0].unverified)
        assertTrue(visible[1].unverified)
        assertTrue(carrierQuietVisibleTargets(emptyList()).isEmpty())
    }

    @Test
    fun snapshotCountsOnlyInstalledAndSkipped() {
        fun snapshot(
            enabled: Boolean,
            supported: Boolean = true,
            vararg states: CarrierQuietTargetState,
        ) = CarrierQuietUiSnapshot(
            supported = supported,
            enabled = enabled,
            chainEnabled = true,
            targets = states.mapIndexed { index, state ->
                CarrierQuietTargetUi(
                    packageName = "pkg$index",
                    note = "组件$index",
                    installed =
                        state != CarrierQuietTargetState.NotInstalled,
                    state = state,
                )
            },
        )
        // None installed.
        val none = snapshot(true)
        assertFalse(none.anyInstalled)
        assertFalse(none.allSilenced)
        assertFalse(none.showRerun)
        // Single silenced / multiple all silenced.
        assertTrue(
            snapshot(true, true, CarrierQuietTargetState.Silenced)
                .allSilenced,
        )
        assertFalse(
            snapshot(true, true, CarrierQuietTargetState.Silenced)
                .showRerun,
        )
        // Partial: rerun offered.
        assertTrue(
            snapshot(
                true, true,
                CarrierQuietTargetState.Silenced,
                CarrierQuietTargetState.Partial,
            ).showRerun,
        )
        // Skipped only: never all-silenced, no rerun button.
        val skippedOnly = snapshot(
            true, true, CarrierQuietTargetState.SystemSkipped,
        )
        assertTrue(skippedOnly.anyInstalled)
        assertFalse(skippedOnly.anyExecutableInstalled)
        assertFalse(skippedOnly.allSilenced)
        assertFalse(skippedOnly.showRerun)
        // Silenced + skipped: every executable component is
        // silenced, so all-silenced; still no rerun button.
        val silencedSkipped = snapshot(
            true, true,
            CarrierQuietTargetState.Silenced,
            CarrierQuietTargetState.SystemSkipped,
        )
        assertTrue(silencedSkipped.allSilenced)
        assertFalse(silencedSkipped.showRerun)
        // Unknown + skipped: rerun for the executable one.
        assertTrue(
            snapshot(
                true, true,
                CarrierQuietTargetState.Unknown,
                CarrierQuietTargetState.SystemSkipped,
            ).showRerun,
        )
        // Switch off / unsupported: no rerun.
        assertFalse(
            snapshot(false, true, CarrierQuietTargetState.Unknown)
                .showRerun,
        )
        assertFalse(
            snapshot(true, false, CarrierQuietTargetState.Unknown)
                .showRerun,
        )
        // Pure derivation agrees.
        assertFalse(quietRerunVisible(true, true, 1, 0, 1))
        assertFalse(quietRerunVisible(true, true, 2, 1, 1))
        assertTrue(quietRerunVisible(true, true, 2, 0, 1))
    }

    @Test
    fun upgradeWithNewComponentRerunsAndRecordsOriginalPermissions() {
        // Before the update: one known component, switch on, all
        // silenced, original permissions recorded.
        val device = FakeDevice()
        device.granted[app.packageName] =
            mutableSetOf("android.permission.ACCESS_FINE_LOCATION")
        val records = FakeRecords()
        val engine = QuietEngine(device.executor(), records)
        engine.silence(listOf(app))
        assertEquals(
            setOf("android.permission.ACCESS_FINE_LOCATION"),
            records.get(app.packageName),
        )
        val beforeUpgrade = CarrierQuietUiSnapshot(
            enabled = true,
            chainEnabled = true,
            targets = listOf(
                CarrierQuietTargetUi(
                    packageName = app.packageName,
                    note = app.label,
                    installed = true,
                    state = CarrierQuietTargetState.Silenced,
                ),
            ),
        )
        assertTrue(beforeUpgrade.allSilenced)
        assertFalse(beforeUpgrade.showRerun)

        // After the update a newly known vendor component is
        // installed and not silenced yet: the snapshot must no
        // longer read all-silenced and must offer 重新执行, so the
        // automatic re-run (which always silences the current
        // installed list) is not skipped as already done.
        val analytics = SelectedApp(
            packageName = "com.miui.analytics",
            label = "小米 Analytics 数据组件",
            requestedPermissions =
                setOf("android.permission.SEND_SMS"),
            unverified = true,
            group = QuietGroup.VENDOR,
        )
        device.granted[analytics.packageName] =
            mutableSetOf("android.permission.SEND_SMS")
        device.running += analytics.packageName
        val afterUpgrade = CarrierQuietUiSnapshot(
            enabled = true,
            chainEnabled = true,
            targets = listOf(
                CarrierQuietTargetUi(
                    packageName = app.packageName,
                    note = app.label,
                    installed = true,
                    state = CarrierQuietTargetState.Silenced,
                ),
                CarrierQuietTargetUi(
                    packageName = analytics.packageName,
                    note = analytics.label,
                    installed = true,
                    unverified = true,
                    group = QuietGroup.VENDOR,
                    state = CarrierQuietTargetState.Unknown,
                ),
            ),
        )
        assertFalse(afterUpgrade.allSilenced)
        assertTrue(afterUpgrade.showRerun)

        // The re-run silences both: the new component's original
        // permissions are recorded first (putIfAbsent), the old
        // record is not overwritten, and both end silenced.
        val report = engine.silence(listOf(app, analytics))
        assertEquals(
            setOf("android.permission.SEND_SMS"),
            records.get(analytics.packageName),
        )
        assertEquals(
            setOf("android.permission.ACCESS_FINE_LOCATION"),
            records.get(app.packageName),
        )
        assertEquals(false, device.networking[analytics.packageName])
        assertTrue(device.granted[analytics.packageName]!!.isEmpty())
        assertTrue(
            report.states.all {
                quietStatus(it) == QuietStatus.SILENCED
            },
        )
    }

    @Test
    fun legacyBackupImportLeavesNoRecordFirstSilenceReadsThisPhone() {
        // A 1.7.4 backup carries another phone's record (SEND_SMS
        // granted there). Import restores only the switch, so this
        // phone still has no record afterwards.
        val decoded = QuietBackup.decode(
            """{"version":1,"enabled":true,"records":{""" +
                """"com.vivo.devicereg":["android.permission.SEND_SMS"]}}""",
        )
        assertTrue(decoded!!.state.enabled)
        val records = FakeRecords()
        assertNull(records.get(app.packageName))

        // On this phone only fine location is really granted, so
        // the first silence records exactly that, and turning off
        // restores only it -- never the imported SEND_SMS.
        val device = FakeDevice()
        device.granted[app.packageName] =
            mutableSetOf("android.permission.ACCESS_FINE_LOCATION")
        val engine = QuietEngine(device.executor(), records)
        engine.silence(listOf(app))
        assertEquals(
            setOf("android.permission.ACCESS_FINE_LOCATION"),
            records.get(app.packageName),
        )
        engine.restore(listOf(app))
        assertEquals(
            setOf("android.permission.ACCESS_FINE_LOCATION"),
            device.granted[app.packageName],
        )
    }

    @Test
    fun confirmUnverifiedNamesOnlyInstalledUnverified() {
        fun ui(note: String, installed: Boolean, unverified: Boolean) =
            CarrierQuietTargetUi(
                packageName = note,
                note = note,
                installed = installed,
                unverified = unverified,
            )
        // None installed unverified: no sentence.
        assertNull(
            carrierQuietUnverifiedNamesText(
                listOf(
                    ui("vivo 移动/电信组件", true, false),
                    ui("魅族移动组件", false, true),
                ),
                "、",
            ),
        )
        assertNull(carrierQuietUnverifiedNamesText(emptyList(), "、"))
        // One installed unverified.
        assertEquals(
            "魅族移动组件",
            carrierQuietUnverifiedNamesText(
                listOf(
                    ui("vivo 移动/电信组件", true, false),
                    ui("魅族移动组件", true, true),
                ),
                "、",
            ),
        )
        // Several: all listed, Chinese 、 / English comma.
        val several = listOf(
            ui("魅族移动组件", true, true),
            ui("小米 OneTrack 数据组件", true, true),
            ui("小米 Analytics 数据组件", true, true),
        )
        assertEquals(
            "魅族移动组件、小米 OneTrack 数据组件、" +
                "小米 Analytics 数据组件",
            carrierQuietUnverifiedNamesText(several, "、"),
        )
        assertEquals(
            "魅族移动组件, 小米 OneTrack 数据组件, " +
                "小米 Analytics 数据组件",
            carrierQuietUnverifiedNamesText(several, ", "),
        )
    }

    @Test
    fun commandResultSucceededOnlyOnRealFailureSignals() {
        // Marker words inside normal stdout are not a failure:
        // package names, help text and the like stay a success.
        assertTrue(
            CommandResult(
                0,
                "com.example.exceptionhandler:allow\n" +
                    "error: none, not allowed list is empty, " +
                    "permission denial count 0",
                "",
            ).succeeded,
        )
        assertTrue(CommandResult(0, "chain:enabled", "").succeeded)
        // A stdout line merely mentioning an exception mid-line
        // is not an exception report either.
        assertTrue(
            CommandResult(
                0, "last SecurityException was yesterday", "",
            ).succeeded,
        )

        // Real failures: a marker in stderr...
        assertFalse(
            CommandResult(
                0, "", "java.lang.SecurityException: blocked",
            ).succeeded,
        )
        assertFalse(
            CommandResult(0, "", "error: unknown command").succeeded,
        )
        assertFalse(
            CommandResult(
                0, "", "operation not allowed for user 0",
            ).succeeded,
        )
        assertFalse(
            CommandResult(
                0, "", "Permission Denial: not allowed to grant",
            ).succeeded,
        )
        // ...or a stdout line starting with an explicit
        // exception class name, even with exit code 0.
        assertFalse(
            CommandResult(
                0,
                "java.lang.SecurityException: blocked by system",
                "",
            ).succeeded,
        )
        assertFalse(
            CommandResult(
                0, "SecurityException: blocked", "",
            ).succeeded,
        )
        assertFalse(
            CommandResult(
                0, "Exception in thread \"main\"", "",
            ).succeeded,
        )
        // Benign zero-count stderr summaries are not failures:
        // the success test must not be narrower than the
        // commands that print them.
        assertTrue(CommandResult(0, "", "0 errors").succeeded)
        assertTrue(CommandResult(0, "", "no errors found").succeeded)
        assertTrue(CommandResult(0, "", "failed: 0").succeeded)
        assertTrue(
            CommandResult(0, "ok", "errors: 0\n0 failed").succeeded,
        )
        // A real failure line next to a benign one still fails.
        assertFalse(
            CommandResult(0, "", "0 errors\nerror: unknown command")
                .succeeded,
        )
        // Non-zero exit always fails.
        assertFalse(CommandResult(1, "", "").succeeded)
    }

    @Test
    fun restoreReadbackFailureKeepsRecordAndRetryClears() {
        val device = FakeDevice()
        device.granted[app.packageName] =
            mutableSetOf("android.permission.ACCESS_FINE_LOCATION")
        val records = FakeRecords()
        // First restore: the grant command reports success but
        // silently does not apply, so the read-back still shows
        // the permission off.
        var swallowGrant = false
        val executor = CommandExecutor { command ->
            if (swallowGrant && command[0] == "pm" &&
                command[1] == "grant"
            ) {
                CommandResult(0, "", "")
            } else {
                device.executor().exec(command)
            }
        }
        val engine = QuietEngine(executor, records)
        engine.silence(listOf(app))
        assertEquals(
            setOf("android.permission.ACCESS_FINE_LOCATION"),
            records.get(app.packageName),
        )

        swallowGrant = true
        val failed = engine.restore(listOf(app))
        // Not confirmed restored: failed step, record kept.
        assertTrue(failed.failedSteps > 0)
        assertEquals(
            setOf("android.permission.ACCESS_FINE_LOCATION"),
            records.get(app.packageName),
        )
        assertEquals(
            NetworkingState.ALLOW, failed.states[0].networking,
        )

        // 再次关闭恢复 with the kept record finishes the job and
        // only then is the record dropped.
        swallowGrant = false
        val retried = engine.restore(listOf(app))
        assertEquals(0, retried.failedSteps)
        assertNull(records.get(app.packageName))
        assertEquals(
            setOf("android.permission.ACCESS_FINE_LOCATION"),
            device.granted[app.packageName],
        )
    }

    @Test
    fun restoreNetworkingReadbackFailureKeepsRecord() {
        val device = FakeDevice()
        device.granted[app.packageName] =
            mutableSetOf("android.permission.ACCESS_FINE_LOCATION")
        val records = FakeRecords()
        var swallowNetworking = false
        val executor = CommandExecutor { command ->
            if (swallowNetworking && command.size == 5 &&
                command[2] == "set-package-networking-enabled" &&
                command[3] == "true"
            ) {
                CommandResult(0, "", "")
            } else {
                device.executor().exec(command)
            }
        }
        val engine = QuietEngine(executor, records)
        engine.silence(listOf(app))

        swallowNetworking = true
        val failed = engine.restore(listOf(app))
        assertTrue(failed.failedSteps > 0)
        assertEquals(
            NetworkingState.DENY, failed.states[0].networking,
        )
        assertEquals(
            setOf("android.permission.ACCESS_FINE_LOCATION"),
            records.get(app.packageName),
        )

        swallowNetworking = false
        val retried = engine.restore(listOf(app))
        assertEquals(0, retried.failedSteps)
        assertNull(records.get(app.packageName))
    }

    @Test
    fun switchStateDisplayAndRestoreRetryVisibility() {
        // On and settled: displays on, auto re-silence allowed,
        // no retry entry.
        val on = QuietSwitchState(
            enabled = true, restoreIncomplete = false,
        )
        assertTrue(on.displayEnabled)
        assertTrue(on.shouldAutoSilence)
        assertFalse(on.showRestoreRetry)

        // Turn-off not confirmed complete: displays off, nothing
        // re-silences automatically, retry entry shows.
        val incomplete = QuietSwitchState(
            enabled = true, restoreIncomplete = true,
        )
        assertFalse(incomplete.displayEnabled)
        assertFalse(incomplete.shouldAutoSilence)
        assertTrue(incomplete.showRestoreRetry)

        // Fully off: displays off, no auto silence, no retry.
        val off = QuietSwitchState(
            enabled = false, restoreIncomplete = false,
        )
        assertFalse(off.displayEnabled)
        assertFalse(off.shouldAutoSilence)
        assertFalse(off.showRestoreRetry)

        assertTrue(quietRestoreRetryVisible(true, true, 1))
        assertFalse(quietRestoreRetryVisible(true, false, 1))
        assertFalse(quietRestoreRetryVisible(false, true, 1))
        // Component deleted / only system-skipped left: the retry
        // button is the exit that writes the switch off, so it
        // stays visible.
        assertTrue(quietRestoreRetryVisible(true, true, 0))
        assertTrue(quietRestoreRetryVisible(true, true, 1, 1))

        // Snapshot level: restore unfinished shows the retry
        // button and never the 重新执行 (re-silence) button.
        val snapshot = CarrierQuietUiSnapshot(
            enabled = false,
            restoreIncomplete = true,
            attention = true,
            targets = listOf(
                CarrierQuietTargetUi(
                    packageName = "com.vivo.devicereg",
                    note = "移动/电信组件",
                    installed = true,
                    state = CarrierQuietTargetState.Partial,
                ),
            ),
        )
        assertTrue(snapshot.showRestoreRetry)
        assertFalse(snapshot.showRerun)
    }

    @Test
    fun configIgnoresUnknownKeysAndSkipsMissingFields() {
        val json = """{"version": 3, "targets": [
            {"package": "com.vivo.devicereg", "note": "移动/电信组件",
             "extra": {"nested": true}, "group": "whatever"},
            {"package": "com.mobiletools.systemhelper"},
            {"note": "没有包名"},
            {"package": "com.miui.analytics", "note": "小米 Analytics 数据组件",
             "group": "vendor", "unverified": true, "future": [1, 2]}
        ]}"""
        val targets = QuietConfig.parse(json)
        assertEquals(2, targets.size)
        // Unknown group falls back to carrier.
        assertEquals(QuietGroup.CARRIER, targets[0].group)
        assertEquals(QuietGroup.VENDOR, targets[1].group)
        assertTrue(targets[1].unverified)
    }

    @Test
    fun noteSixExistsInChineseAndEnglish() {
        val zh = repoFile(
            "gkd-app/src/commonMain/composeResources/" +
                "values-zh/strings.xml",
        ).readText()
        val en = repoFile(
            "gkd-app/src/commonMain/composeResources/" +
                "values/strings.xml",
        ).readText()
        assertTrue(zh.contains("carrier_quiet_note_6"))
        assertTrue(zh.contains("联网限制总开关"))
        assertTrue(zh.contains("不是没关成功"))
        assertTrue(en.contains("carrier_quiet_note_6"))
        assertTrue(en.contains("master switch stays on"))
        assertTrue(
            en.contains("does not mean turning off failed"),
        )
        // The confirm-dialog unverified sentence exists in both.
        assertTrue(zh.contains("carrier_quiet_confirm_unverified"))
        assertTrue(zh.contains("尚未在真机上验证"))
        assertTrue(en.contains("carrier_quiet_confirm_unverified"))
        assertTrue(
            en.contains("Not yet verified on a real device"),
        )
    }

    // Regression: a config read/parse failure yielding an empty
    // list must not be cached for the process; the next call reads
    // again. Only a successful non-empty parse is cached.
    @Test
    fun targetsCacheRetriesAfterFailureAndCachesSuccess() {
        val valid = """{"targets": [
            {"package": "com.vivo.devicereg",
             "note": "移动/电信组件"}
        ]}"""
        var reads = 0
        val cache = QuietTargetsCache()
        // Read failure: empty, not cached.
        assertTrue(cache.load { reads++; null }.isEmpty())
        // Parse failure: empty, not cached.
        assertTrue(cache.load { reads++; "not json" }.isEmpty())
        // Parses but empty: still not cached.
        assertTrue(
            cache.load { reads++; """{"targets": []}""" }.isEmpty(),
        )
        assertEquals(3, reads)
        // Success: read again and cached from here on.
        val targets = cache.load { reads++; valid }
        assertEquals(1, targets.size)
        assertEquals("com.vivo.devicereg", targets[0].packageName)
        assertEquals(4, reads)
        val again = cache.load { reads++; null }
        assertEquals(targets, again)
        assertEquals(4, reads)
    }

    // Regression: a suspending refresh waits for the operation
    // mutex, so the snapshot read right after is fresh; the
    // non-suspending refresh keeps queueing behind the operation
    // instead of blocking its caller.
    @Test
    fun refreshAwaitWaitsForMutexQueuedRefreshDoesNot() =
        runBlocking {
            val mutex = Mutex()
            val scope = CoroutineScope(
                SupervisorJob() + Dispatchers.Default,
            )
            val gate = QuietRefreshGate(mutex, scope)
            var snapshot = "old"

            mutex.lock()
            try {
                // Non-suspending: returns at once, refresh queued.
                gate.refreshQueued { }
                assertEquals("old", snapshot)

                // Suspending: does not return while locked.
                val awaited = async {
                    gate.refreshAwait { snapshot = "fresh" }
                    snapshot
                }
                delay(100)
                assertFalse(awaited.isCompleted)
                assertEquals("old", snapshot)

                mutex.unlock()
                // After the lock frees, the awaited refresh has
                // run before the caller reads the snapshot.
                assertEquals(
                    "fresh",
                    withTimeout(5_000) { awaited.await() },
                )
            } finally {
                if (mutex.isLocked) mutex.unlock()
            }
        }

    // The queued refresh still runs once the operation releases
    // the mutex (markFirstConfirmSeen / backup restore path).
    @Test
    fun queuedRefreshRunsAfterMutexReleased() = runBlocking {
        val mutex = Mutex()
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Default,
        )
        val gate = QuietRefreshGate(mutex, scope)
        val refreshed = CompletableDeferred<Unit>()
        mutex.withLock {
            gate.refreshQueued { refreshed.complete(Unit) }
            assertFalse(refreshed.isCompleted)
        }
        withTimeout(5_000) { refreshed.await() }
    }

    @Test
    fun chainOffOnlyByExplicitPathAndReadBack() {
        val device = FakeDevice()
        val engine = QuietEngine(device.executor(), FakeRecords())
        engine.silence(listOf(app))
        assertTrue(device.chainEnabled)
        // Turning the silence off leaves the master switch on.
        engine.restore(listOf(app))
        assertTrue(device.chainEnabled)
        // The explicit path turns it off and reads it back.
        val report = engine.chainOff(listOf(app))
        assertFalse(device.chainEnabled)
        assertEquals(false, report.chainEnabled)
        assertEquals(0, report.failedSteps)
        // Snapshot offers the path only after a completed
        // restore with the master switch still on.
        assertTrue(
            CarrierQuietUiSnapshot(
                enabled = false,
                restoreIncomplete = false,
                chainEnabled = true,
            ).showChainOff,
        )
        assertFalse(
            CarrierQuietUiSnapshot(
                enabled = true,
                chainEnabled = true,
            ).showChainOff,
        )
        assertFalse(
            CarrierQuietUiSnapshot(
                enabled = false,
                restoreIncomplete = true,
                chainEnabled = true,
            ).showChainOff,
        )
        assertFalse(
            CarrierQuietUiSnapshot(
                enabled = false,
                chainEnabled = false,
            ).showChainOff,
        )
    }

    @Test
    fun restoreStillStoppedStaysIncompleteUntilReallyCleared() {
        val device = FakeDevice()
        device.granted[app.packageName] =
            mutableSetOf("android.permission.ACCESS_FINE_LOCATION")
        val records = FakeRecords()
        // Unstop command silently does not apply (ROM without the
        // subcommand): read-back still stopped=true.
        var swallowUnstop = false
        val executor = CommandExecutor { command ->
            if (swallowUnstop && (
                    command[2] == "set-stopped-state" ||
                        (command[0] == "pm" && command[1] == "enable")
                    )
            ) {
                CommandResult(0, "", "")
            } else {
                device.executor().exec(command)
            }
        }
        val engine = QuietEngine(executor, records)
        engine.silence(listOf(app))
        assertTrue(app.packageName in device.stopped)

        swallowUnstop = true
        val restored = engine.restore(listOf(app))
        // Networking and permissions are back, but the
        // force-stop flag still reads stopped: that is not a
        // completed restore, and the record stays for retry.
        assertTrue(restored.failedSteps > 0)
        assertEquals(true, restored.states[0].stopped)
        assertTrue(
            restored.steps.any {
                it.action == "恢复确认" && !it.success
            },
        )
        assertEquals(
            setOf("android.permission.ACCESS_FINE_LOCATION"),
            records.get(app.packageName),
        )
        // Retry once the un-stop really applies: now the
        // read-back clears and the record goes.
        swallowUnstop = false
        val retried = engine.restore(listOf(app))
        assertEquals(false, retried.states[0].stopped)
        assertTrue(
            retried.steps.any {
                it.action == "恢复确认" && it.success
            },
        )
        assertNull(records.get(app.packageName))
    }

    @Test
    fun restoreGrantsForegroundLocationBeforeBackground() {
        val device = FakeDevice()
        val locApp = SelectedApp(
            packageName = "com.vivo.devicereg",
            label = "移动/电信组件",
            requestedPermissions = setOf(
                "android.permission.ACCESS_BACKGROUND_LOCATION",
                "android.permission.ACCESS_FINE_LOCATION",
                "android.permission.ACCESS_COARSE_LOCATION",
            ),
        )
        device.granted[locApp.packageName] = mutableSetOf(
            "android.permission.ACCESS_BACKGROUND_LOCATION",
            "android.permission.ACCESS_FINE_LOCATION",
        )
        val records = FakeRecords()
        val engine = QuietEngine(device.executor(), records)
        engine.silence(listOf(locApp))
        assertTrue(device.granted[locApp.packageName]!!.isEmpty())
        val restored = engine.restore(listOf(locApp))
        assertEquals(
            setOf(
                "android.permission.ACCESS_BACKGROUND_LOCATION",
                "android.permission.ACCESS_FINE_LOCATION",
            ),
            device.granted[locApp.packageName],
        )
        assertEquals(0, restored.failedSteps)
        assertNull(records.get(locApp.packageName))
    }

    @Test
    fun recordNotPersistedSkipsSilence() {
        val device = FakeDevice()
        device.granted[app.packageName] =
            mutableSetOf("android.permission.SEND_SMS")
        // Records store that never actually persists.
        val broken = object : PermissionRecords {
            override fun get(packageName: String): Set<String>? = null
            override fun putIfAbsent(
                packageName: String,
                granted: Set<String>,
            ): Set<String> = granted
            override fun clear(packageName: String) = Unit
        }
        val engine = QuietEngine(device.executor(), broken)
        val report = engine.silence(listOf(app))
        assertTrue(report.steps.any { !it.success })
        // Nothing was revoked or restricted without a record.
        assertFalse(
            device.commands.any { it[0] == "pm" && it[1] == "revoke" },
        )
        assertEquals(
            setOf("android.permission.SEND_SMS"),
            device.granted[app.packageName],
        )
    }

    @Test
    fun backupOffAutoRerunAndReinstallDecisions() {
        // Backup says off: a real restore is owed whenever a
        // silence is in place, a restore is unfinished, or
        // records exist; otherwise off is already true.
        assertTrue(quietBackupOffNeedsRestore(true, false, false))
        assertTrue(quietBackupOffNeedsRestore(false, true, false))
        assertTrue(quietBackupOffNeedsRestore(false, false, true))
        assertFalse(quietBackupOffNeedsRestore(false, false, false))

        // A queued auto re-silence that lands after turn-off is
        // dropped; while still on it may run.
        assertTrue(
            quietAutoRerunStillWanted(
                QuietSwitchState(enabled = true, restoreIncomplete = false),
            ),
        )
        assertFalse(
            quietAutoRerunStillWanted(
                QuietSwitchState(enabled = true, restoreIncomplete = true),
            ),
        )
        assertFalse(
            quietAutoRerunStillWanted(
                QuietSwitchState(enabled = false, restoreIncomplete = false),
            ),
        )

        // Record from before an uninstall+reinstall is dropped;
        // same install or legacy no-marker keeps it.
        assertTrue(quietRecordBelongsToInstall(100L, 100L))
        assertFalse(quietRecordBelongsToInstall(100L, 200L))
        assertTrue(quietRecordBelongsToInstall(null, 200L))
    }

    @Test
    fun stoppedParserReadsUser0Only() {
        assertEquals(
            true,
            QuietParsers.parseUser0Stopped(
                "Package [x]:\n  User 0: installed=true stopped=true\n" +
                    "  User 10: installed=true stopped=false\n",
            ),
        )
        assertEquals(
            false,
            QuietParsers.parseUser0Stopped(
                "  User 0: installed=true stopped=false notLaunched=false\n",
            ),
        )
        assertNull(
            QuietParsers.parseUser0Stopped("  User 0: installed=true\n"),
        )
        assertNull(QuietParsers.parseUser0Stopped("garbage"))
        // stopped= 折到 User 0 段下一行也读得到，不读 User 10。
        assertEquals(
            true,
            QuietParsers.parseUser0Stopped(
                "  User 0: installed=true\n    stopped=true\n" +
                    "  User 10: installed=true stopped=false\n",
            ),
        )
    }

    // ---- User-added （自选） components ----

    private val customApp = SelectedApp(
        packageName = "com.example.data",
        label = "示例数据组件",
        requestedPermissions = setOf(
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.SEND_SMS",
        ),
        uid = 10234,
        custom = true,
    )

    @Test
    fun customSilenceRecordsAndRestoresOriginalNetworking() {
        val device = FakeDevice()
        // Networking was already restricted before the silence,
        // and only SEND_SMS was granted.
        device.networking[customApp.packageName] = false
        device.granted[customApp.packageName] =
            mutableSetOf("android.permission.SEND_SMS")
        device.running += customApp.packageName
        val records = FakeRecords()
        val engine = QuietEngine(device.executor(), records)

        val silenced = engine.silence(listOf(customApp))
        assertEquals(0, silenced.failedSteps)
        assertEquals(
            NetworkingState.DENY,
            records.getNetworking(customApp.packageName),
        )
        assertEquals(
            setOf("android.permission.SEND_SMS"),
            records.get(customApp.packageName),
        )
        assertTrue(device.granted[customApp.packageName]!!.isEmpty())

        // Repeat silence never overwrites either original record,
        // even though networking reads restricted now.
        engine.silence(listOf(customApp))
        assertEquals(
            NetworkingState.DENY,
            records.getNetworking(customApp.packageName),
        )
        assertEquals(
            setOf("android.permission.SEND_SMS"),
            records.get(customApp.packageName),
        )

        val restored = engine.restore(listOf(customApp))
        assertEquals(0, restored.failedSteps)
        // Back to the original state: networking stays restricted
        // (it was restricted before), the granted permission is
        // back, the ungranted one is not invented.
        assertEquals(false, device.networking[customApp.packageName])
        assertEquals(
            setOf("android.permission.SEND_SMS"),
            device.granted[customApp.packageName],
        )
        assertFalse(customApp.packageName in device.stopped)
        assertNull(records.get(customApp.packageName))
        assertNull(records.getNetworking(customApp.packageName))
    }

    @Test
    fun customRestoreReopensNetworkingThatWasOpen() {
        val device = FakeDevice()
        device.granted[customApp.packageName] = mutableSetOf()
        val records = FakeRecords()
        val engine = QuietEngine(device.executor(), records)
        engine.silence(listOf(customApp))
        assertEquals(
            NetworkingState.ALLOW,
            records.getNetworking(customApp.packageName),
        )
        engine.restore(listOf(customApp))
        assertEquals(true, device.networking[customApp.packageName])
        assertNull(records.getNetworking(customApp.packageName))
    }

    @Test
    fun customUnreadableNetworkingSkipsPackage() {
        val device = FakeDevice()
        device.failOn += listOf(
            "cmd", "connectivity",
            "get-package-networking-enabled", customApp.packageName,
        )
        val records = FakeRecords()
        val engine = QuietEngine(device.executor(), records)
        val report = engine.silence(listOf(customApp))
        // Nothing was restricted: without the original networking
        // state, restore could not put it back faithfully.
        assertFalse(
            device.commands.any {
                it.contains("set-package-networking-enabled") &&
                    it.contains("false")
            },
        )
        assertFalse(
            device.commands.any { it[0] == "pm" && it[1] == "revoke" },
        )
        assertTrue(report.steps.any { !it.success })
    }

    @Test
    fun validatorAllowsRegisteredCustomOnly() {
        val pkg = "com.example.data"
        val custom = setOf(pkg)
        val commands = listOf(
            listOf(
                "cmd", "connectivity",
                "set-package-networking-enabled", "false", pkg,
            ),
            listOf(
                "cmd", "connectivity",
                "get-package-networking-enabled", pkg,
            ),
            listOf(
                "pm", "revoke", "--user", "0", pkg,
                "android.permission.SEND_SMS",
            ),
            listOf("am", "force-stop", "--user", "0", pkg),
            listOf("pidof", pkg),
            listOf("dumpsys", "package", pkg),
            listOf(
                "cmd", "package", "set-stopped-state",
                "--user", "0", pkg, "false",
            ),
        )
        for (command in commands) {
            assertTrue(QuietValidator.isAllowed(command, custom))
            assertTrue(
                QuietValidator.operationFor(command, custom) != null,
            )
            // Not registered: refused, exactly like before.
            assertFalse(QuietValidator.isAllowed(command))
            assertNull(QuietValidator.operationFor(command))
        }
        // Injection-shaped names are refused even when a caller
        // puts them in the registered set.
        for (bad in listOf(
            "com.example.data;rm -rf /",
            "com.example.data\$(id)",
            "com.example.data|cat",
            "com.example.data extra",
            "../com.example.data",
            "com.example..data",
            "9com.example.data",
        )) {
            assertFalse(
                QuietValidator.isAllowed(
                    listOf("am", "force-stop", "--user", "0", bad),
                    setOf(bad),
                ),
            )
        }
        // Never-packages stay refused even when registered.
        for (never in listOf(
            "com.dustan.skipread",
            "com.dustan.skipread.debug",
            "moe.shizuku.privileged.api",
        )) {
            assertFalse(
                QuietValidator.isAllowed(
                    listOf("am", "force-stop", "--user", "0", never),
                    setOf(never),
                ),
            )
        }
        // Preset packages keep working with no custom set.
        assertTrue(
            QuietValidator.isAllowed(
                listOf(
                    "am", "force-stop", "--user", "0",
                    "com.vivo.devicereg",
                ),
            ),
        )
    }

    @Test
    fun customAddValidation() {
        val existing = listOf(
            QuietCustomEntry("com.example.data", "示例"),
        )
        assertEquals(
            QuietCustomReject.InvalidFormat,
            quietCustomBasicReject("not a package", existing),
        )
        assertEquals(
            QuietCustomReject.OwnPackage,
            quietCustomBasicReject("com.dustan.skipread", existing),
        )
        assertEquals(
            QuietCustomReject.OwnPackage,
            quietCustomBasicReject(
                "com.dustan.skipread.debug", existing,
            ),
        )
        assertEquals(
            QuietCustomReject.ShizukuPackage,
            quietCustomBasicReject(
                "moe.shizuku.privileged.api", existing,
            ),
        )
        assertEquals(
            QuietCustomReject.PresetDuplicate,
            quietCustomBasicReject("com.vivo.devicereg", existing),
        )
        assertEquals(
            QuietCustomReject.AlreadyAdded,
            quietCustomBasicReject("com.example.data", existing),
        )
        val full = (1..QuietCustom.MAX_ENTRIES).map {
            QuietCustomEntry("com.example.p$it", "p$it")
        }
        assertEquals(
            QuietCustomReject.LimitReached,
            quietCustomBasicReject("com.example.more", full),
        )
        assertNull(
            quietCustomBasicReject("com.example.other", existing),
        )
        // Identity: key system components are refused; an
        // ordinary system app with a normal UID may be added.
        assertEquals(
            QuietCustomReject.SystemIdentity,
            quietCustomIdentityReject(1000, null, 10123),
        )
        assertEquals(
            QuietCustomReject.SystemIdentity,
            quietCustomIdentityReject(1001, null, 10123),
        )
        assertEquals(
            QuietCustomReject.SystemIdentity,
            quietCustomIdentityReject(
                10234, "android.uid.system", 10123,
            ),
        )
        assertEquals(
            QuietCustomReject.SystemIdentity,
            quietCustomIdentityReject(null, null, 10123),
        )
        assertEquals(
            QuietCustomReject.OwnPackage,
            quietCustomIdentityReject(10123, null, 10123),
        )
        assertNull(quietCustomIdentityReject(10234, null, 10123))
        // Any sharedUserId is refused, system or not: the
        // shared UID's permissions/networking belong to every
        // sibling package, not just the one named.
        assertEquals(
            QuietCustomReject.SystemIdentity,
            quietCustomIdentityReject(
                10234, "com.example.shared", 10123,
            ),
        )
    }

    @Test
    fun customStoreRoundTripAndSanitize() {
        val entries = listOf(
            QuietCustomEntry(
                "com.example.data", "示例数据组件",
                enabled = true, firstConfirmSeen = true,
            ),
            QuietCustomEntry("com.example.other", "另一个组件"),
        )
        assertEquals(
            entries,
            QuietCustomStore.decode(QuietCustomStore.encode(entries)),
        )
        assertEquals(emptyList<QuietCustomEntry>(), QuietCustomStore.decode(null))
        assertEquals(emptyList<QuietCustomEntry>(), QuietCustomStore.decode("junk"))
        // Anything that could not have been added through the
        // dialog is dropped on read, duplicates keep the first.
        val dirty = QuietCustomStore.sanitize(
            listOf(
                QuietCustomEntry("com.vivo.devicereg", "preset"),
                QuietCustomEntry("com.dustan.skipread", "own"),
                QuietCustomEntry("moe.shizuku.privileged.api", "shizuku"),
                QuietCustomEntry("bad name", "bad"),
                QuietCustomEntry("com.example.data", "first"),
                QuietCustomEntry("com.example.data", "second"),
                QuietCustomEntry("com.example.other", "  "),
            ),
        )
        assertEquals(
            listOf("com.example.data", "com.example.other"),
            dirty.map { it.packageName },
        )
        assertEquals("first", dirty[0].label)
        assertEquals("com.example.other", dirty[1].label)
        val many = (1..30).map {
            QuietCustomEntry("com.example.p$it", "p$it")
        }
        assertEquals(
            QuietCustom.MAX_ENTRIES,
            QuietCustomStore.sanitize(many).size,
        )
    }

    @Test
    fun customDeleteAndRestoreJudgement() {
        // Only a record owes restore commands: switched on
        // or mid-restore with no record was never restricted
        // by us and deletes/switches off directly.
        assertFalse(
            quietCustomDeleteNeedsRestore(
                QuietPackagePresence.Installed, hasPermissionRecord = false,
            ),
        )
        assertTrue(
            quietCustomDeleteNeedsRestore(
                QuietPackagePresence.Installed, hasPermissionRecord = true,
            ),
        )
        // Unreadable with a record still owes the restore:
        // the caller fails and keeps entry and record.
        assertTrue(
            quietCustomDeleteNeedsRestore(
                QuietPackagePresence.Unreadable, hasPermissionRecord = true,
            ),
        )
        assertFalse(
            quietCustomDeleteNeedsRestore(
                QuietPackagePresence.Unreadable, hasPermissionRecord = false,
            ),
        )
        // Proven absent: restrictions went with the
        // uninstall, so delete never needs a restore.
        assertFalse(
            quietCustomDeleteNeedsRestore(
                QuietPackagePresence.NotInstalled,
                hasPermissionRecord = true,
            ),
        )

        fun state(
            networking: NetworkingState,
            stopped: Boolean?,
            smsGranted: Boolean?,
        ) = PackageState(
            packageName = "com.example.data",
            label = "示例",
            networking = networking,
            networkingDetail = "",
            permissions = listOf(
                PermissionState(
                    "android.permission.SEND_SMS", true, smsGranted,
                ),
            ),
            runningPids = emptyList(),
            processDetail = "",
            stopped = stopped,
        )
        val recorded = setOf("android.permission.SEND_SMS")
        val requested = recorded
        // Original networking was restricted: restore is only
        // complete back at DENY, not at ALLOW.
        assertTrue(
            quietRestoreConfirmed(
                state(NetworkingState.DENY, false, true),
                recorded, requested, NetworkingState.DENY,
                chainEnabled = true,
            ),
        )
        assertFalse(
            quietRestoreConfirmed(
                state(NetworkingState.ALLOW, false, true),
                recorded, requested, NetworkingState.DENY,
                chainEnabled = true,
            ),
        )
        assertFalse(
            quietRestoreConfirmed(
                state(NetworkingState.DENY, true, true),
                recorded, requested, NetworkingState.DENY,
                chainEnabled = true,
            ),
        )
        assertFalse(
            quietRestoreConfirmed(
                state(NetworkingState.DENY, false, null),
                recorded, requested, NetworkingState.DENY,
                chainEnabled = true,
            ),
        )
        assertFalse(
            quietRestoreConfirmed(
                null, recorded, requested, NetworkingState.DENY,
                chainEnabled = true,
            ),
        )
        // DENY original with chain3 off or unreadable: the
        // deny flag restricts nothing, so the restore is not
        // confirmed and the record must stay.
        for (chain in listOf(false, null)) {
            assertFalse(
                quietRestoreConfirmed(
                    state(NetworkingState.DENY, false, true),
                    recorded, requested, NetworkingState.DENY,
                    chainEnabled = chain,
                ),
            )
        }
        // ALLOW original needs no chain3: reopening is real
        // whether the master switch is on or off.
        assertTrue(
            quietRestoreConfirmed(
                state(NetworkingState.ALLOW, false, true),
                recorded, requested, NetworkingState.ALLOW,
                chainEnabled = false,
            ),
        )
    }

    @Test
    fun customBackupPlanRestoresRemovedAndDisabled() {
        val current = listOf(
            QuietCustomEntry(
                "com.example.data", "示例", enabled = true,
            ),
            QuietCustomEntry(
                "com.example.other", "另一个", enabled = true,
            ),
            QuietCustomEntry("com.example.off", "关着的"),
        )
        val imported = listOf(
            QuietCustomEntry("com.example.other", "另一个"),
            QuietCustomEntry(
                "com.example.new", "新的", enabled = true,
            ),
        )
        val plan = quietCustomBackupPlan(current, imported)
        // Removed-while-on and switched-off-by-backup both owe a
        // real restore; the already-off one does not.
        assertEquals(
            listOf("com.example.data", "com.example.other"),
            plan.toRestore.map { it.packageName },
        )
        assertEquals(
            listOf("com.example.other", "com.example.new"),
            plan.finalEntries.map { it.packageName },
        )
        // Imported-on was confirmed where the backup was made.
        assertTrue(plan.finalEntries[1].firstConfirmSeen)
        assertFalse(plan.finalEntries[1].restoreIncomplete)
    }

    @Test
    fun keyRolesAreRefusedWhateverTheUid() {
        assertNull(quietCustomKeyRoleReject(QuietKeyRoles()))
        for (roles in listOf(
            QuietKeyRoles(defaultHome = true),
            QuietKeyRoles(defaultDialer = true),
            QuietKeyRoles(defaultSms = true),
            QuietKeyRoles(defaultInputMethod = true),
            QuietKeyRoles(persistent = true),
        )) {
            assertEquals(
                QuietCustomReject.KeyRole,
                quietCustomKeyRoleReject(roles),
            )
        }
    }

    @Test
    fun autoSilenceOnInstallOnlyForWantedComponents() {
        val entries = listOf(
            QuietCustomEntry(
                "com.example.on", "开着的", enabled = true,
            ),
            QuietCustomEntry("com.example.off", "关着的"),
            QuietCustomEntry(
                "com.example.mid", "恢复中",
                enabled = true, restoreIncomplete = true,
            ),
        )
        assertTrue(
            quietAutoSilenceOnInstall(
                "com.example.on", false, entries,
            ),
        )
        assertFalse(
            quietAutoSilenceOnInstall(
                "com.example.off", false, entries,
            ),
        )
        // Mid-restore never re-silences on reinstall.
        assertFalse(
            quietAutoSilenceOnInstall(
                "com.example.mid", false, entries,
            ),
        )
        // Known component only while the master switch is on.
        assertTrue(
            quietAutoSilenceOnInstall(
                "com.vivo.devicereg", true, entries,
            ),
        )
        assertFalse(
            quietAutoSilenceOnInstall(
                "com.vivo.devicereg", false, entries,
            ),
        )
        assertFalse(
            quietAutoSilenceOnInstall(
                "com.example.other", true, entries,
            ),
        )
    }

    @Test
    fun backupImportClearsOrphanRecordsOnly() {
        val current = listOf(
            QuietCustomEntry(
                "com.example.on", "开着的", enabled = true,
            ),
            QuietCustomEntry(
                "com.example.mid", "恢复中",
                enabled = true, restoreIncomplete = true,
            ),
            QuietCustomEntry("com.example.off", "关着的"),
        )
        val recorded = setOf(
            "com.example.on",
            "com.example.mid",
            "com.example.off",
            "com.example.deleted",
            "com.example.imported-on",
        )
        // Live (on / mid-restore) records stay; off, deleted and
        // not-yet-silenced imported records are orphan snapshots.
        assertEquals(
            setOf(
                "com.example.off",
                "com.example.deleted",
                "com.example.imported-on",
            ),
            quietCustomBackupRecordsToClear(current, recorded),
        )
    }

    @Test
    fun restoreUnreadableStoppedFlagNeedsActualReadBack() {
        val device = FakeDevice()
        device.omitStoppedFlag = true
        device.granted[app.packageName] =
            mutableSetOf("android.permission.SEND_SMS")
        val records = FakeRecords()
        val engine = QuietEngine(device.executor(), records)
        engine.silence(listOf(app))
        assertEquals(false, device.networking[app.packageName])

        // No stopped flag to parse and no package-manager
        // read-back either: a command claiming success is not
        // proof the force-stop cleared, so the restore stays
        // unfinished and the record stays.
        val restored = engine.restore(listOf(app))
        assertTrue(restored.failedSteps > 0)
        assertNull(restored.states[0].stopped)
        assertEquals(
            setOf("android.permission.SEND_SMS"),
            records.get(app.packageName),
        )
        // With an actual package-manager read-back saying not
        // stopped, the same restore completes.
        val withReader = QuietEngine(
            device.executor(), records,
            stoppedReader = { pkg -> pkg in device.stopped },
        )
        val confirmed = withReader.restore(listOf(app))
        assertEquals(false, confirmed.states[0].stopped)
        assertTrue(
            confirmed.steps.any {
                it.action == "恢复确认" && it.success
            },
        )
        assertNull(records.get(app.packageName))
    }

    @Test
    fun restoreUnreadableStoppedFlagUnstopFailureStaysIncomplete() {
        val device = FakeDevice()
        device.omitStoppedFlag = true
        val records = FakeRecords()
        val engine = QuietEngine(device.executor(), records)
        engine.silence(listOf(app))
        device.failOn += listOf(
            "cmd", "package", "set-stopped-state",
            "--user", "0", app.packageName, "false",
        )
        device.failOn += listOf(
            "cmd", "package", "set-stopped-state",
            app.packageName, "false",
        )
        device.failOn += listOf(
            "pm", "enable", "--user", "0", app.packageName,
        )
        val restored = engine.restore(listOf(app))
        // Nothing read back cleared: not complete, record kept.
        assertTrue(restored.failedSteps > 0)
        assertTrue(
            restored.steps.any {
                it.action == "恢复确认" && !it.success
            },
        )
        assertTrue(records.get(app.packageName) != null)
    }

    @Test
    fun stoppedParserAcceptsMStoppedSpelling() {
        assertEquals(
            true,
            QuietParsers.parseUser0Stopped(
                "  User 0: installed=true mStopped=true\n",
            ),
        )
        assertEquals(
            false,
            QuietParsers.parseUser0Stopped(
                "  User 0: installed=true Stopped=false\n",
            ),
        )
    }

    @Test
    fun systemIdentityRestoreOnlyWithRecordFlag() {
        val device = FakeDevice()
        val records = FakeRecords()
        val engine = QuietEngine(device.executor(), records)
        // Silenced here first, then the package became a system
        // identity (uid 1000): record exists, networking denied.
        records.map["com.example.data"] =
            setOf("android.permission.SEND_SMS")
        device.networking["com.example.data"] = false
        device.stopped += "com.example.data"
        val becameSystem = SelectedApp(
            packageName = "com.example.data",
            label = "示例",
            requestedPermissions =
                setOf("android.permission.SEND_SMS"),
            uid = 1000,
            custom = true,
        )
        // Without the restore-only flag: skipped, record kept.
        val skipped = engine.restore(listOf(becameSystem))
        assertTrue(skipped.states[0].systemSkipped)
        assertEquals(false, device.networking["com.example.data"])
        assertTrue(records.get("com.example.data") != null)

        // With it: restorative commands run and confirm.
        val restored = engine.restore(
            listOf(
                becameSystem.copy(
                    restoreOnlySystemIdentity = true,
                ),
            ),
        )
        assertEquals(0, restored.failedSteps)
        assertEquals(true, device.networking["com.example.data"])
        assertTrue(
            "android.permission.SEND_SMS" in
                device.granted["com.example.data"].orEmpty(),
        )
        assertNull(records.get("com.example.data"))

        // Silencing it stays forbidden even with the flag set.
        device.commands.clear()
        engine.silence(
            listOf(
                becameSystem.copy(
                    restoreOnlySystemIdentity = true,
                ),
            ),
        )
        assertFalse(
            device.commands.any {
                it.contains("set-package-networking-enabled") &&
                    it.contains("false")
            },
        )
    }

    @Test
    fun customAttentionBlocksFakeSilenced() {
        fun snapshot(
            customState: CarrierQuietTargetState,
            customEnabled: Boolean = true,
            customInstalled: Boolean = true,
        ) = CarrierQuietUiSnapshot(
            enabled = true,
            chainEnabled = true,
            targets = listOf(
                CarrierQuietTargetUi(
                    packageName = "com.vivo.devicereg",
                    note = "移动/电信组件",
                    installed = true,
                    state = CarrierQuietTargetState.Silenced,
                ),
            ),
            custom = listOf(
                CarrierQuietCustomUi(
                    packageName = "com.example.data",
                    label = "示例",
                    installed = customInstalled,
                    enabled = customEnabled,
                    state = customState,
                ),
            ),
        )
        // Known components silenced, custom one not: attention,
        // and allSilenced itself counts the custom component,
        // so home and circle agree it is not 已静默.
        val partial = snapshot(CarrierQuietTargetState.Partial)
        assertFalse(partial.allSilenced)
        assertTrue(partial.customAttention)
        // Not checked yet also blocks 已静默 (no read-back, no
        // claim), without counting as partial attention.
        assertFalse(
            snapshot(CarrierQuietTargetState.Unknown).allSilenced,
        )
        assertFalse(
            snapshot(CarrierQuietTargetState.NotSilenced)
                .allSilenced,
        )
        // A custom component that became a system identity is
        // excluded from the wanted count, but not from the
        // verdict: the user asked for it silenced and it is
        // not, so allSilenced/displaySilenced are false even
        // though every counted component is silenced — the
        // circle must not read 已静默 while showPartial is
        // also true, whichever the page checks first. The
        // exclusion is explained in the failed list.
        val becameSystem =
            snapshot(CarrierQuietTargetState.SystemSkipped)
        assertFalse(becameSystem.allSilenced)
        assertFalse(becameSystem.displaySilenced)
        assertEquals(1, becameSystem.excludedWantedCustom.size)
        assertEquals(1, becameSystem.wantedCount)
        assertEquals(
            listOf("示例" to "已变成系统身份，不能静默，不计入静默数量"),
            becameSystem.failedItems.map {
                it.name to it.stuckReason
            },
        )
        assertTrue(becameSystem.showPartial)
        // Custom silenced, switched off, or uninstalled intent:
        // the known components decide.
        assertTrue(
            snapshot(CarrierQuietTargetState.Silenced).allSilenced,
        )
        assertTrue(
            snapshot(
                CarrierQuietTargetState.Partial,
                customEnabled = false,
            ).allSilenced,
        )
        assertTrue(
            snapshot(
                CarrierQuietTargetState.NotInstalled,
                customInstalled = false,
            ).allSilenced,
        )
        assertTrue(
            snapshot(CarrierQuietTargetState.NotSilenced)
                .customAttention,
        )
        assertTrue(
            snapshot(CarrierQuietTargetState.SystemSkipped)
                .customAttention,
        )
        // Silenced, unchecked, switched off or uninstalled
        // intent: no attention.
        assertFalse(
            snapshot(CarrierQuietTargetState.Silenced)
                .customAttention,
        )
        assertFalse(
            snapshot(CarrierQuietTargetState.Unknown)
                .customAttention,
        )
        assertFalse(
            snapshot(
                CarrierQuietTargetState.Partial,
                customEnabled = false,
            ).customAttention,
        )
        assertFalse(
            snapshot(
                CarrierQuietTargetState.NotInstalled,
                customInstalled = false,
            ).customAttention,
        )
    }

    @Test
    fun circleCountsCustomPartialAndKeyRoleReasonInline() {
        // Master switch off, one custom on but not silenced,
        // one custom silenced: circle shows partial and the
        // count includes the user-added components.
        val snapshot = CarrierQuietUiSnapshot(
            enabled = false,
            chainEnabled = true,
            targets = listOf(
                CarrierQuietTargetUi(
                    packageName = "com.vivo.devicereg",
                    note = "移动/电信组件",
                    installed = true,
                    state = CarrierQuietTargetState.NotSilenced,
                ),
            ),
            custom = listOf(
                CarrierQuietCustomUi(
                    packageName = "com.example.a",
                    label = "甲",
                    installed = true,
                    enabled = true,
                    state = CarrierQuietTargetState.Silenced,
                ),
                CarrierQuietCustomUi(
                    packageName = "com.example.b",
                    label = "乙",
                    installed = true,
                    enabled = true,
                    state = CarrierQuietTargetState.Partial,
                ),
                CarrierQuietCustomUi(
                    packageName = "com.example.c",
                    label = "丙",
                    installed = true,
                    enabled = false,
                    state = CarrierQuietTargetState.NotSilenced,
                ),
            ),
        )
        assertTrue(snapshot.showPartial)
        // 1.7.43: preset counts as wanted whenever a custom
        // component is on, so vivo not silenced is in the
        // count and the failed list.
        assertEquals(3, snapshot.wantedCount)
        assertEquals(1, snapshot.wantedSilencedCount)
        assertFalse(snapshot.displaySilenced)
        assertEquals(
            listOf("移动/电信组件", "乙"),
            snapshot.failedItems.map { it.name },
        )
        assertTrue(snapshot.showRestoreAll)
        // Key role unreadable: inline reason, not a bare
        // 未检查 that leaves the user guessing why it
        // cannot turn on.
        assertEquals(
            CarrierQuietCustomHint.KeyRoleUnreadable,
            carrierQuietCustomHint(
                CarrierQuietCustomUi(
                    packageName = "com.example.d",
                    label = "丁",
                    installed = true,
                    enabled = false,
                    keyRole = null,
                    state = CarrierQuietTargetState.Unknown,
                ),
            ),
        )
        assertEquals(
            CarrierQuietCustomHint.KeyRoleSkipped,
            carrierQuietCustomHint(
                CarrierQuietCustomUi(
                    packageName = "com.example.e",
                    label = "戊",
                    installed = true,
                    enabled = false,
                    keyRole = true,
                    state = CarrierQuietTargetState.NotSilenced,
                ),
            ),
        )
    }


    @Test
    fun bossDeviceVivoNotSilencedCustomTwelveOnePartial() {
        // Boss device 2027-01-01: vivo not silenced, 12
        // user-added, health component partial, rest silenced.
        // Circle must read 部分成功 (never 已静默）, count
        // 11 / 13, and list vivo + health with stuck items.
        val custom = (1..12).map { i ->
            CarrierQuietCustomUi(
                packageName = "com.example.c$i",
                label = if (i == 1) "健康组件" else "自选$i",
                installed = true,
                enabled = true,
                state = if (i == 1) {
                    CarrierQuietTargetState.Partial
                } else {
                    CarrierQuietTargetState.Silenced
                },
                stuckReason = if (i == 1) "进程运行中" else "",
            )
        }
        val snapshot = CarrierQuietUiSnapshot(
            enabled = true,
            chainEnabled = true,
            targets = listOf(
                CarrierQuietTargetUi(
                    packageName = "com.vivo.devicereg",
                    note = "vivo 移动/电信组件",
                    installed = true,
                    state = CarrierQuietTargetState.NotSilenced,
                    stuckReason = "联网未限制",
                ),
            ),
            custom = custom,
        )
        assertFalse(snapshot.displaySilenced)
        assertTrue(snapshot.showPartial)
        assertEquals(13, snapshot.wantedCount)
        assertEquals(11, snapshot.wantedSilencedCount)
        assertEquals(
            listOf(
                "vivo 移动/电信组件" to "联网未限制",
                "健康组件" to "进程运行中",
            ),
            snapshot.failedItems.map { it.name to it.stuckReason },
        )
        assertTrue(snapshot.showRestoreAll)
        // Legacy state (master off, custom on) same verdict:
        // never 已静默 while vivo is not silenced.
        val legacy = snapshot.copy(enabled = false)
        assertFalse(legacy.displaySilenced)
        assertTrue(legacy.showPartial)
        assertEquals(13, legacy.wantedCount)
        // Individually switched-off custom is not a failure.
        val oneOff = snapshot.copy(
            targets = listOf(
                snapshot.targets[0].copy(
                    state = CarrierQuietTargetState.Silenced,
                    stuckReason = "",
                ),
            ),
            custom = custom.map {
                if (it.label == "健康组件") {
                    it.copy(
                        enabled = false,
                        state = CarrierQuietTargetState.NotSilenced,
                    )
                } else {
                    it
                }
            },
        )
        assertTrue(oneOff.displaySilenced)
        assertFalse(oneOff.showPartial)
        // Unfinished restore + key role: reason first.
        assertEquals(
            CarrierQuietCustomHint.KeyRoleSkipped,
            carrierQuietCustomHint(
                CarrierQuietCustomUi(
                    packageName = "com.example.k",
                    label = "关键",
                    installed = true,
                    enabled = true,
                    restoreIncomplete = true,
                    keyRole = true,
                    state = CarrierQuietTargetState.NotSilenced,
                ),
            ),
        )
        assertEquals(
            CarrierQuietCustomHint.KeyRoleUnreadable,
            carrierQuietCustomHint(
                CarrierQuietCustomUi(
                    packageName = "com.example.k2",
                    label = "读不到",
                    installed = true,
                    enabled = true,
                    restoreIncomplete = true,
                    keyRole = null,
                    state = CarrierQuietTargetState.NotSilenced,
                ),
            ),
        )
    }

    @Test
    fun stoppedTrueNeverClearedByRunningPids() {
        fun state(stopped: Boolean?, pids: List<Int>?) =
            PackageState(
                packageName = "com.example.data",
                label = "示例",
                networking = NetworkingState.ALLOW,
                networkingDetail = "",
                permissions = emptyList(),
                runningPids = pids,
                processDetail = "",
                stopped = stopped,
            )
        // Still stopped wins over a running pid list, even when
        // the un-stop command claimed success.
        assertFalse(
            quietStoppedCleared(state(true, listOf(1234)), true),
        )
        assertFalse(quietStoppedCleared(state(true, null), true))
        // Not stopped is proof; an unreadable flag falls back
        // only to a running process, never to the un-stop
        // command merely claiming success.
        assertTrue(quietStoppedCleared(state(false, null), false))
        assertTrue(
            quietStoppedCleared(state(null, listOf(1234)), false),
        )
        assertFalse(quietStoppedCleared(state(null, emptyList()), true))
        assertFalse(
            quietStoppedCleared(state(null, emptyList()), false),
        )
        assertFalse(quietStoppedCleared(null, true))
    }

    @Test
    fun keyRoleHolderFallsBackToCandidates() {
        val candidates = listOf("com.example.launcher", "com.other.home")
        // Holder among the candidates decides outright.
        assertEquals(
            true,
            quietKeyRoleHolderDecision(
                "com.example.launcher",
                "com.example.launcher",
                candidates,
                candidatesRequired = true,
            ),
        )
        assertEquals(
            false,
            quietKeyRoleHolderDecision(
                "com.example.data", "com.example.launcher",
                candidates, candidatesRequired = true,
            ),
        )
        // Holder reading back as the package itself is a key
        // role even when the candidate query came back empty.
        assertEquals(
            true,
            quietKeyRoleHolderDecision(
                "com.example.launcher",
                "com.example.launcher",
                emptyList(),
                candidatesRequired = true,
            ),
        )
        // No default set (null / blank / system chooser / vendor
        // selector not among the candidates): a candidate is
        // refused, a non-candidate is not refused just because
        // the default is unset.
        for (holder in listOf(
            null, "", "android", "com.vendor.selector",
        )) {
            assertEquals(
                true,
                quietKeyRoleHolderDecision(
                    "com.example.launcher", holder, candidates,
                    candidatesRequired = true,
                ),
            )
            assertEquals(
                false,
                quietKeyRoleHolderDecision(
                    "com.example.data", holder, candidates,
                    candidatesRequired = true,
                ),
            )
        }
        // Empty candidates: unconfirmed where candidates are
        // required (home always; dialer/SMS on telephony
        // devices), not a refusal where they are not (tablet).
        assertNull(
            quietKeyRoleHolderDecision(
                "com.example.data", null, emptyList(),
                candidatesRequired = true,
            ),
        )
        assertNull(
            quietKeyRoleHolderDecision(
                "com.example.data", "com.vendor.selector",
                emptyList(), candidatesRequired = true,
            ),
        )
        assertEquals(
            false,
            quietKeyRoleHolderDecision(
                "com.example.data", null, emptyList(),
                candidatesRequired = false,
            ),
        )
    }

    @Test
    fun customOnlySnapshotCountsInstalledAndSilenced() {
        fun snapshot(
            customState: CarrierQuietTargetState,
            customEnabled: Boolean = true,
            customInstalled: Boolean = true,
        ) = CarrierQuietUiSnapshot(
            enabled = false,
            chainEnabled = true,
            targets = emptyList(),
            custom = listOf(
                CarrierQuietCustomUi(
                    packageName = "com.example.data",
                    label = "示例",
                    installed = customInstalled,
                    enabled = customEnabled,
                    state = customState,
                ),
            ),
        )
        // Only user-added components on this phone: installed
        // counts, and silenced is reachable on home and circle.
        val silenced = snapshot(CarrierQuietTargetState.Silenced)
        assertTrue(silenced.anyInstalled)
        assertFalse(silenced.anyPresetInstalled)
        assertTrue(silenced.anyExecutableInstalled)
        assertTrue(silenced.allSilenced)
        assertTrue(silenced.displaySilenced)
        // Not read back yet / not silenced: never 已静默.
        assertFalse(
            snapshot(CarrierQuietTargetState.Unknown)
                .displaySilenced,
        )
        assertFalse(
            snapshot(CarrierQuietTargetState.NotSilenced)
                .displaySilenced,
        )
        // Switched off or uninstalled: nothing wanted, no claim.
        val off = snapshot(
            CarrierQuietTargetState.Silenced,
            customEnabled = false,
        )
        assertTrue(off.anyInstalled)
        assertFalse(off.anyExecutableInstalled)
        assertFalse(off.displaySilenced)
        val gone = snapshot(
            CarrierQuietTargetState.NotInstalled,
            customInstalled = false,
        )
        assertFalse(gone.anyInstalled)
        assertFalse(gone.displaySilenced)
    }

    @Test
    fun defaultInputMethodPackageParsing() {
        assertEquals(
            "com.example.ime",
            quietDefaultInputMethodPackage(
                "com.example.ime/.ImeService",
            ),
        )
        assertEquals(
            "com.example.ime",
            quietDefaultInputMethodPackage(
                "com.example.ime/com.example.ime.ImeService",
            ),
        )
        // Missing / blank / malformed: unconfirmed, caller
        // refuses instead of guessing it is not the keyboard.
        assertNull(quietDefaultInputMethodPackage(null))
        assertNull(quietDefaultInputMethodPackage(""))
        assertNull(quietDefaultInputMethodPackage("  "))
        assertNull(quietDefaultInputMethodPackage("com.example.ime"))
        assertNull(quietDefaultInputMethodPackage("/.ImeService"))
        assertNull(quietDefaultInputMethodPackage("com.example.ime/"))
    }

    @Test
    fun installCallbacksDedupAndSourceFilter() {
        val dedup = QuietInstallDedup(windowMillis = 15_000L)
        // One install, several paths at once: first only.
        assertTrue(dedup.shouldHandle("com.example.data", 1_000L))
        assertFalse(dedup.shouldHandle("com.example.data", 1_100L))
        assertFalse(dedup.shouldHandle("com.example.data", 15_999L))
        // Another package is independent; a later separate
        // install of the same package triggers again.
        assertTrue(dedup.shouldHandle("com.example.other", 2_000L))
        assertTrue(dedup.shouldHandle("com.example.data", 16_000L))
        // Clock moved backwards never suppresses.
        assertTrue(dedup.shouldHandle("com.example.data", 5_000L))

        assertTrue(
            quietInstallSourceTriggers(
                "broadcast:android.intent.action.PACKAGE_ADDED",
            ),
        )
        assertTrue(
            quietInstallSourceTriggers(
                "broadcast:android.intent.action.PACKAGE_REPLACED",
            ),
        )
        assertTrue(
            quietInstallSourceTriggers(
                "LauncherApps.onPackageAdded(user=UserHandle{0})",
            ),
        )
        assertTrue(
            quietInstallSourceTriggers(
                "LauncherApps.onPackageChanged(user=UserHandle{0})",
            ),
        )
        assertFalse(
            quietInstallSourceTriggers(
                "broadcast:android.intent.action.PACKAGE_REMOVED",
            ),
        )
        assertFalse(
            quietInstallSourceTriggers(
                "LauncherApps.onPackageRemoved(user=UserHandle{0})",
            ),
        )
    }

    @Test
    fun attentionSubtitleAndBannerMatchRealButtons() {
        // Subtitle names 重新执行 only when the button shows.
        assertEquals(
            CarrierQuietAttentionSubtitle.Rerun,
            carrierQuietAttentionSubtitle(showRerun = true),
        )
        assertEquals(
            CarrierQuietAttentionSubtitle.NoRerun,
            carrierQuietAttentionSubtitle(showRerun = false),
        )
        // Preset all silenced + confirmed key-role custom not
        // silenced: attention without a re-run button.
        val keyRoleOnly = CarrierQuietUiSnapshot(
            enabled = true,
            chainEnabled = true,
            targets = listOf(
                CarrierQuietTargetUi(
                    packageName = "pkg0", note = "组件0",
                    installed = true,
                    state = CarrierQuietTargetState.Silenced,
                ),
            ),
            custom = listOf(
                CarrierQuietCustomUi(
                    packageName = "com.example.data",
                    label = "示例", installed = true,
                    enabled = true, keyRole = true,
                    state = CarrierQuietTargetState.NotSilenced,
                ),
            ),
        )
        assertTrue(keyRoleOnly.customAttention)
        assertFalse(keyRoleOnly.showRerun)
        assertEquals(
            CarrierQuietAttentionSubtitle.NoRerun,
            carrierQuietAttentionSubtitle(keyRoleOnly.showRerun),
        )
        // Banner: unreadable key role on a switched-off row
        // raises nothing; switched on it does.
        fun snap(enabled: Boolean) = CarrierQuietUiSnapshot(
            custom = listOf(
                CarrierQuietCustomUi(
                    packageName = "com.example.data",
                    label = "示例", installed = true,
                    enabled = enabled, keyRole = null,
                    state = CarrierQuietTargetState.Unknown,
                ),
            ),
        )
        assertFalse(snap(enabled = false).keyRoleUnreadable)
        assertTrue(snap(enabled = true).keyRoleUnreadable)
    }

    @Test
    fun confirmedKeyRoleNotMaskedByUnreadableChannel() {
        // IME confirmed, home unreadable: still confirmed.
        val ime = quietKeyRolesFromDecisions(
            defaultHome = null, defaultDialer = false,
            defaultSms = false, defaultInputMethod = true,
            persistent = false,
        )
        assertTrue(ime!!.isKeyRole)
        assertTrue(ime.defaultInputMethod)
        // Home confirmed, dialer unreadable: still confirmed.
        val home = quietKeyRolesFromDecisions(
            defaultHome = true, defaultDialer = null,
            defaultSms = null, defaultInputMethod = false,
            persistent = false,
        )
        assertTrue(home!!.isKeyRole)
        // Nothing confirmed + one unreadable: unconfirmed.
        assertNull(
            quietKeyRolesFromDecisions(
                defaultHome = null, defaultDialer = false,
                defaultSms = false, defaultInputMethod = false,
                persistent = false,
            ),
        )
        // All confirmed not key role: plain false roles.
        val none = quietKeyRolesFromDecisions(
            defaultHome = false, defaultDialer = false,
            defaultSms = false, defaultInputMethod = false,
            persistent = false,
        )
        assertFalse(none!!.isKeyRole)
    }

    @Test
    fun chainOffNeverCountsAsSilenced() {
        val device = FakeDevice()
        val engine = QuietEngine(device.executor(), FakeRecords())
        val silenced = engine.silence(listOf(app))
        assertEquals(
            QuietStatus.SILENCED,
            quietStatus(silenced.states[0], silenced.chainEnabled),
        )
        // Chain3 turned off afterwards: the deny flag restricts
        // nothing, so status, counts and the snapshot all stop
        // claiming 已静默 and the count is not a fake full one.
        device.chainEnabled = false
        val checked = engine.check(listOf(app))
        assertEquals(false, checked.chainEnabled)
        assertEquals(
            QuietStatus.PARTIAL,
            quietStatus(checked.states[0], checked.chainEnabled),
        )
        assertEquals(
            0, quietCounts(checked.states, checked.chainEnabled)
                .silenced,
        )
        fun snapshot(chain: Boolean?) = CarrierQuietUiSnapshot(
            enabled = true,
            chainEnabled = chain,
            targets = listOf(
                CarrierQuietTargetUi(
                    packageName = app.packageName,
                    note = app.label,
                    installed = true,
                    state = CarrierQuietTargetState.Silenced,
                ),
            ),
        )
        assertTrue(snapshot(true).displaySilenced)
        for (chain in listOf(false, null)) {
            val off = snapshot(chain)
            assertFalse(off.displaySilenced)
            assertEquals(1, off.wantedCount)
            assertEquals(0, off.wantedSilencedCount)
            assertTrue(off.showRerun)
            assertTrue(off.showRestoreAll)
            assertEquals(
                "联网限制总开关", off.failedItems.first().name,
            )
        }
        assertTrue(snapshot(false).showPartial)
    }

    @Test
    fun restoreAllAlwaysAvailableWhileOn() {
        fun snapshot(
            enabled: Boolean,
            state: CarrierQuietTargetState,
            chain: Boolean? = true,
        ) = CarrierQuietUiSnapshot(
            enabled = enabled,
            chainEnabled = chain,
            targets = listOf(
                CarrierQuietTargetUi(
                    packageName = app.packageName,
                    note = app.label,
                    installed = true,
                    state = state,
                ),
            ),
        )
        // Fully silenced, partial, unknown, chain off: the
        // button is always there while the switch is on.
        for (state in CarrierQuietTargetState.entries) {
            assertTrue(snapshot(true, state).showRestoreAll)
        }
        assertTrue(
            snapshot(
                true, CarrierQuietTargetState.Silenced,
                chain = false,
            ).showRestoreAll,
        )
        // Off and nothing unfinished: nothing to restore.
        assertFalse(
            snapshot(false, CarrierQuietTargetState.NotSilenced)
                .showRestoreAll,
        )
        // Restore unfinished alone keeps it.
        assertTrue(
            CarrierQuietUiSnapshot(restoreIncomplete = true)
                .showRestoreAll,
        )
    }

    @Test
    fun presetRecordsAndRestoresOriginalNetworking() {
        val device = FakeDevice()
        // Preset component already restricted before silencing.
        device.networking[app.packageName] = false
        device.granted[app.packageName] =
            mutableSetOf("android.permission.SEND_SMS")
        val records = FakeRecords()
        val engine = QuietEngine(device.executor(), records)
        engine.silence(listOf(app))
        assertEquals(
            NetworkingState.DENY,
            records.getNetworking(app.packageName),
        )
        val restored = engine.restore(listOf(app))
        assertEquals(0, restored.failedSteps)
        // Restore puts the original restriction back instead of
        // reopening networking we never restricted.
        assertEquals(false, device.networking[app.packageName])
        assertNull(records.getNetworking(app.packageName))
        assertNull(records.get(app.packageName))
    }

    @Test
    fun missingPermissionInDumpsysIsUnreadableNotOff() {
        // Runtime section exists but a requested permission is
        // absent from it: unreadable, never "not granted".
        val device = FakeDevice()
        val executor = CommandExecutor { command ->
            if (command[0] == "dumpsys") {
                CommandResult(
                    0,
                    "Package [x]:\n  User 0: installed=true " +
                        "enabled=0 stopped=false\n" +
                        "    runtime permissions:\n" +
                        "    android.permission.SEND_SMS: " +
                        "granted=true, flags=[ ]\n",
                    "",
                )
            } else {
                device.executor().exec(command)
            }
        }
        val records = FakeRecords()
        val engine = QuietEngine(executor, records)
        val report = engine.silence(listOf(app))
        // ACCESS_FINE_LOCATION is requested but absent: the
        // package is skipped, nothing revoked, no record.
        assertTrue(report.steps.any { !it.success })
        assertNull(records.get(app.packageName))
        assertFalse(
            device.commands.any {
                it[0] == "pm" && it[1] == "revoke"
            },
        )
        // Read-back likewise reports it unreadable, so it can
        // never fake a silenced permission.
        val checked = engine.check(listOf(app))
        val fine = checked.states[0].permissions.first {
            it.permission ==
                "android.permission.ACCESS_FINE_LOCATION"
        }
        assertNull(fine.granted)
        // No runtime section at all is unreadable too.
        assertNull(
            QuietParsers.parseUser0RuntimePermissions(
                "  User 0: installed=true\n",
            ),
        )
    }

    @Test
    fun presetKeyRoleIsNeverSilencedButRestores() {
        val device = FakeDevice()
        device.granted[app.packageName] =
            mutableSetOf("android.permission.SEND_SMS")
        device.running += app.packageName
        val records = FakeRecords()
        val engine = QuietEngine(device.executor(), records)
        for (keyRole in listOf(true, null)) {
            device.commands.clear()
            val report = engine.silence(
                listOf(app.copy(keyRole = keyRole)),
            )
            assertTrue(report.steps.any { !it.success })
            assertFalse(
                device.commands.any {
                    it.contains("set-package-networking-enabled") &&
                        it.contains("false")
                },
            )
            assertFalse(
                device.commands.any {
                    it[0] == "pm" && it[1] == "revoke"
                },
            )
            assertFalse(
                device.commands.any { it[0] == "am" },
            )
            assertNull(records.get(app.packageName))
        }
        // Restore still runs for a key-role component that
        // was silenced before it became one (record exists).
        // Without a record restore sends nothing at all.
        records.map[app.packageName] =
            setOf("android.permission.SEND_SMS")
        records.networking[app.packageName] =
            NetworkingState.ALLOW
        records.enabled[app.packageName] = true
        device.networking[app.packageName] = false
        device.granted[app.packageName] = mutableSetOf()
        device.stopped += app.packageName
        val restored = engine.restore(
            listOf(app.copy(keyRole = true)),
        )
        assertEquals(true, device.networking[app.packageName])
        assertFalse(app.packageName in device.stopped)
        assertTrue(
            restored.steps.any {
                it.action == "恢复确认" && it.success
            },
        )
    }

    @Test
    fun presetSingleSwitchOptOutIsNotWanted() {
        fun snapshot(targetEnabled: Boolean) =
            CarrierQuietUiSnapshot(
                enabled = true,
                chainEnabled = true,
                targets = listOf(
                    CarrierQuietTargetUi(
                        packageName = app.packageName,
                        note = app.label,
                        installed = true,
                        enabled = targetEnabled,
                        state =
                            CarrierQuietTargetState.NotSilenced,
                    ),
                    CarrierQuietTargetUi(
                        packageName = other.packageName,
                        note = other.label,
                        installed = true,
                        state = CarrierQuietTargetState.Silenced,
                    ),
                ),
            )
        // Individually off: not wanted, not a failure, the
        // rest can still read 已静默.
        val optOut = snapshot(targetEnabled = false)
        assertEquals(1, optOut.wantedCount)
        assertEquals(1, optOut.wantedSilencedCount)
        assertTrue(optOut.displaySilenced)
        assertFalse(optOut.showPartial)
        assertTrue(optOut.failedItems.isEmpty())
        assertFalse(optOut.showRerun)
        // Individually on but not silenced: wanted and failed.
        val on = snapshot(targetEnabled = true)
        assertEquals(2, on.wantedCount)
        assertFalse(on.displaySilenced)
        assertTrue(on.showPartial)
        assertTrue(on.showRerun)
    }

    @Test
    fun customSilencedCountOnlyCountsWanted() {
        fun custom(enabled: Boolean) = CarrierQuietCustomUi(
            packageName = "com.example.data",
            label = "示例",
            installed = true,
            enabled = enabled,
            state = CarrierQuietTargetState.Silenced,
        )
        val on = CarrierQuietUiSnapshot(
            enabled = true,
            chainEnabled = true,
            custom = listOf(custom(enabled = true)),
        )
        assertEquals(1, on.customSilencedCount)
        // Switched off but still reading restricted: not
        // counted, and chain off counts nothing silenced.
        assertEquals(
            0,
            on.copy(custom = listOf(custom(enabled = false)))
                .customSilencedCount,
        )
        assertEquals(
            0, on.copy(chainEnabled = false).customSilencedCount,
        )
    }

    @Test
    fun restoreOriginalDenyOpensChainToClearRecord() {
        // Silenced here, original networking already DENY.
        // Chain3 has since been turned off: putting the deny
        // flag back restricts nothing while it is off, and a
        // restore that left it alone could never confirm —
        // every retry failed the same way. The restore now
        // opens chain3 itself, says in the log that this
        // global switch also makes other restricted apps'
        // restrictions take effect, and then confirms.
        val device = FakeDevice()
        device.chainEnabled = false
        device.networking[app.packageName] = true
        device.granted[app.packageName] = mutableSetOf()
        device.stopped += app.packageName
        val records = FakeRecords()
        records.map[app.packageName] =
            setOf("android.permission.SEND_SMS")
        records.networking[app.packageName] = NetworkingState.DENY
        records.enabled[app.packageName] = true
        val engine = QuietEngine(device.executor(), records)

        val restored = engine.restore(listOf(app))
        assertTrue(device.chainEnabled)
        assertTrue(
            device.commands.any {
                it == listOf(
                    "cmd", "connectivity",
                    "set-chain3-enabled", "true",
                )
            },
        )
        assertTrue(
            restored.steps.any {
                it.action == "打开联网限制总开关" && it.success &&
                    it.detail.contains("全局开关") &&
                    it.detail.contains("其他被限制应用")
            },
        )
        assertEquals(false, device.networking[app.packageName])
        assertTrue(
            restored.steps.any {
                it.action == "恢复确认" && it.success &&
                    it.detail.contains("启用状态")
            },
        )
        assertNull(records.get(app.packageName))
        assertNull(records.getNetworking(app.packageName))
        assertNull(records.getEnabled(app.packageName))

        // An ALLOW-only restore does not touch chain3: no
        // DENY original needs it, and opening the global
        // switch would needlessly activate other apps'
        // restrictions.
        val allowDevice = FakeDevice()
        allowDevice.chainEnabled = false
        allowDevice.networking[app.packageName] = false
        allowDevice.granted[app.packageName] = mutableSetOf()
        allowDevice.stopped += app.packageName
        val allowRecords = FakeRecords()
        allowRecords.map[app.packageName] =
            setOf("android.permission.SEND_SMS")
        allowRecords.networking[app.packageName] =
            NetworkingState.ALLOW
        allowRecords.enabled[app.packageName] = true
        val allowRestored = QuietEngine(
            allowDevice.executor(), allowRecords,
        ).restore(listOf(app))
        assertFalse(allowDevice.chainEnabled)
        assertFalse(
            allowDevice.commands.any {
                it.contains("set-chain3-enabled")
            },
        )
        assertTrue(
            allowRestored.steps.any {
                it.action == "恢复确认" && it.success
            },
        )
        assertNull(allowRecords.get(app.packageName))
    }

    @Test
    fun silenceRereadImmediatelyBeforeCommands() {
        // Became a key role after selection: the tight
        // re-read blocks every silence command for it.
        val device = FakeDevice()
        device.granted[app.packageName] =
            mutableSetOf("android.permission.SEND_SMS")
        val records = FakeRecords()
        val becameKeyRole = QuietEngine(
            device.executor(), records,
            preSilenceReread = { it.copy(keyRole = true) },
        )
        val blocked = becameKeyRole.silence(listOf(app))
        assertTrue(blocked.steps.any { !it.success })
        assertFalse(
            device.commands.any {
                it.contains("set-package-networking-enabled") ||
                    (it[0] == "pm" && it[1] == "revoke") ||
                    it[0] == "am"
            },
        )
        assertNull(records.get(app.packageName))

        // Unreadable at re-read: skipped, never silenced on
        // the stale selection reading.
        val unreadable = QuietEngine(
            device.executor(), records,
            preSilenceReread = { null },
        )
        val skipped = unreadable.silence(listOf(app))
        assertTrue(
            skipped.steps.any {
                it.action == "发命令前复查" && !it.success
            },
        )
        assertNull(records.get(app.packageName))

        // Fresh enabled state and requested permissions are
        // what gets recorded and revoked, not the stale ones.
        val freshDevice = FakeDevice()
        freshDevice.granted[app.packageName] =
            mutableSetOf("android.permission.SEND_SMS")
        val freshRecords = FakeRecords()
        val fresh = QuietEngine(
            freshDevice.executor(), freshRecords,
            preSilenceReread = {
                it.copy(
                    applicationEnabled = false,
                    requestedPermissions =
                        setOf("android.permission.SEND_SMS"),
                )
            },
        )
        fresh.silence(listOf(app))
        assertEquals(
            false, freshRecords.getEnabled(app.packageName),
        )
        assertFalse(
            freshDevice.commands.any {
                it.contains(
                    "android.permission.ACCESS_FINE_LOCATION",
                ) && it[0] == "pm"
            },
        )
    }

    @Test
    fun sharedCustomNeverSilencedButRestoresWithRecord() {
        val shared = SelectedApp(
            packageName = "com.example.data",
            label = "示例",
            requestedPermissions =
                setOf("android.permission.SEND_SMS"),
            uid = 10234,
            sharedUserId = "com.example.shared",
            custom = true,
        )
        val device = FakeDevice()
        device.granted[shared.packageName] =
            mutableSetOf("android.permission.SEND_SMS")
        val records = FakeRecords()
        val engine = QuietEngine(device.executor(), records)

        // Silence: skipped with the reason named, no command
        // restricts the shared UID, state never silenced.
        val silenced = engine.silence(listOf(shared))
        assertTrue(
            silenced.steps.any {
                it.action == "共享身份检查" && !it.success
            },
        )
        assertTrue(silenced.states[0].systemSkipped)
        assertFalse(
            device.commands.any {
                it.contains("set-package-networking-enabled") ||
                    (it[0] == "pm" && it[1] == "revoke") ||
                    it[0] == "am"
            },
        )
        assertNull(records.get(shared.packageName))

        // Silenced before it became shared (record exists):
        // restore still runs and confirms.
        records.map[shared.packageName] =
            setOf("android.permission.SEND_SMS")
        records.networking[shared.packageName] =
            NetworkingState.ALLOW
        records.enabled[shared.packageName] = true
        device.networking[shared.packageName] = false
        device.granted[shared.packageName] = mutableSetOf()
        device.stopped += shared.packageName
        device.chainEnabled = true
        val restored = engine.restore(
            listOf(
                shared.copy(restoreOnlySystemIdentity = true),
            ),
        )
        assertTrue(
            restored.steps.any {
                it.action == "恢复确认" && it.success
            },
        )
        assertEquals(true, device.networking[shared.packageName])
        assertNull(records.get(shared.packageName))

        // A known preset component with its own sharedUserId
        // and a normal UID is not a user-added shared
        // identity and still silences — the fixed preset list
        // is vetted and the Unicom component is exactly this
        // case, so blocking it would make a known component
        // unsilenceable. The shared-UID impact is stated in
        // the log instead of assumed away. (A system/phone
        // shared identity is skipped as a system identity.)
        val presetDevice = FakeDevice()
        presetDevice.granted[app.packageName] =
            mutableSetOf("android.permission.SEND_SMS")
        val presetEngine = QuietEngine(
            presetDevice.executor(), FakeRecords(),
        )
        val presetReport = presetEngine.silence(
            listOf(
                app.copy(
                    uid = 10123,
                    sharedUserId = "com.mobiletools.shared",
                ),
            ),
        )
        assertEquals(
            false, presetDevice.networking[app.packageName],
        )
        assertTrue(
            presetReport.steps.any {
                it.action == "共享身份检查" && it.success &&
                    it.detail.contains("com.mobiletools.shared") &&
                    it.detail.contains("同身份的其它包")
            },
        )
    }

    @Test
    fun noPermissionRecordRestoreOnlyClearsRecords() {
        // Only enabled/networking records, no permission
        // record: those two are written before the permission
        // record and before any silence command, so their
        // presence alone proves the silence never reached
        // its commands. Restore must send no command for the
        // package at all — no networking change, no
        // pm disable/enable, no un-stop, no grant — because
        // the current state is the user's own. It only
        // clears the leftover records. (The recorded DENY
        // must not open chain3 either.)
        val device = FakeDevice()
        device.chainEnabled = false
        device.networking[app.packageName] = true
        device.granted[app.packageName] =
            mutableSetOf("android.permission.SEND_SMS")
        device.stopped += app.packageName
        val records = FakeRecords()
        records.enabled[app.packageName] = false
        records.networking[app.packageName] = NetworkingState.DENY
        val engine = QuietEngine(device.executor(), records)

        val report = engine.restore(listOf(app))
        assertEquals(true, device.networking[app.packageName])
        assertTrue(app.packageName in device.stopped)
        assertFalse(app.packageName in device.disabled)
        assertFalse(device.chainEnabled)
        assertFalse(
            device.commands.any {
                it.contains("set-package-networking-enabled") ||
                    it.contains("set-stopped-state") ||
                    it.contains("set-chain3-enabled") ||
                    (it[0] == "pm" &&
                        it[1] in listOf(
                            "disable", "enable", "grant",
                        ))
            },
        )
        assertTrue(
            report.steps.any {
                it.action == "恢复确认" && it.success &&
                    it.detail.contains("原始记录已清除")
            },
        )
        assertNull(records.getEnabled(app.packageName))
        assertNull(records.getNetworking(app.packageName))
        assertNull(records.get(app.packageName))

        // An empty permission record is a real record, not
        // a missing one: nothing was granted, but the
        // silence commands did run, so restore still puts
        // networking and the disabled state back.
        val emptyDevice = FakeDevice()
        emptyDevice.chainEnabled = true
        emptyDevice.networking[app.packageName] = false
        emptyDevice.granted[app.packageName] = mutableSetOf()
        emptyDevice.stopped += app.packageName
        val emptyRecords = FakeRecords()
        emptyRecords.map[app.packageName] = emptySet()
        emptyRecords.networking[app.packageName] =
            NetworkingState.ALLOW
        emptyRecords.enabled[app.packageName] = false
        val emptyReport = QuietEngine(
            emptyDevice.executor(), emptyRecords,
        ).restore(listOf(app))
        assertEquals(true, emptyDevice.networking[app.packageName])
        assertTrue(app.packageName in emptyDevice.disabled)
        assertTrue(
            emptyReport.steps.any {
                it.action == "恢复确认" && it.success &&
                    it.detail.contains("启用状态")
            },
        )
        assertNull(emptyRecords.get(app.packageName))
        assertNull(emptyRecords.getNetworking(app.packageName))
        assertNull(emptyRecords.getEnabled(app.packageName))
    }

    @Test
    fun snapshotFailedItemsExplainExcludedAndIncomplete() {
        val snapshot = CarrierQuietUiSnapshot(
            enabled = true,
            chainEnabled = true,
            targets = listOf(
                CarrierQuietTargetUi(
                    packageName = "com.vivo.devicereg",
                    note = "移动/电信组件",
                    installed = true,
                    state = CarrierQuietTargetState.Silenced,
                ),
                CarrierQuietTargetUi(
                    packageName = "com.mobiletools.systemhelper",
                    note = "联通组件",
                    installed = true,
                    enabled = false,
                    restoreIncomplete = true,
                    state = CarrierQuietTargetState.Partial,
                ),
            ),
            custom = listOf(
                CarrierQuietCustomUi(
                    packageName = "com.example.mid",
                    label = "恢复中",
                    installed = true,
                    enabled = false,
                    restoreIncomplete = true,
                    state = CarrierQuietTargetState.Partial,
                ),
                CarrierQuietCustomUi(
                    packageName = "com.example.shared",
                    label = "共享的",
                    installed = true,
                    enabled = true,
                    sharedIdentity = true,
                    state = CarrierQuietTargetState.Unknown,
                ),
                CarrierQuietCustomUi(
                    packageName = "com.example.unreadable",
                    label = "读不到的",
                    installed = true,
                    enabled = true,
                    keyRole = null,
                    unreadable = true,
                    state = CarrierQuietTargetState.Unknown,
                ),
            ),
        )
        // Wanted count: the silenced preset plus the
        // unreadable custom. Restore-unfinished and shared
        // rows are excluded from it, never re-silenced by a
        // re-run, and counted in the failed list instead.
        assertEquals(2, snapshot.wantedCount)
        assertEquals(1, snapshot.wantedSilencedCount)
        assertFalse(snapshot.displaySilenced)
        assertTrue(snapshot.showPartial)
        assertTrue(snapshot.customAttention)
        assertEquals(
            listOf(
                "读不到的" to "状态读不到，不能确认已静默",
                "联通组件" to "未完全恢复，请再次关闭恢复",
                "恢复中" to "未完全恢复，请再次关闭恢复",
                "共享的" to
                    "与其它应用共享身份，不能静默，不计入静默数量",
            ),
            snapshot.failedItems.map {
                it.name to it.stuckReason
            },
        )
    }

    @Test
    fun excludedJudgedOnSamePresenceReadAsInstalledList() {
        // The installed-list read dropped b, c and d. Exclusion
        // is judged on that same read's presence, never a
        // second read: a second read succeeding for b used to
        // leave it neither in the engine nor in the excluded
        // set, and the operation reported overall success
        // over a component never silenced.
        val presence = mapOf(
            "com.example.a" to QuietPackagePresence.Installed,
            "com.example.b" to QuietPackagePresence.Unreadable,
            "com.example.c" to QuietPackagePresence.NotInstalled,
            // Reading installed yet missing from the list
            // should not happen from one consistent read; if
            // it ever does, it is excluded, never success.
            "com.example.d" to QuietPackagePresence.Installed,
            // e has no presence recorded at all: not proven
            // absent, so excluded too.
        )
        assertEquals(
            setOf(
                "com.example.b", "com.example.d", "com.example.e",
            ),
            quietExcludedNotInstalledPackages(
                wantedPackages = listOf(
                    "com.example.a", "com.example.b",
                    "com.example.c", "com.example.d",
                    "com.example.e",
                ),
                installedPackages = setOf("com.example.a"),
                presenceByPackage = presence,
            ),
        )
        // Proven absent is the only non-exclusion: its
        // switch-on intent silences on reinstall.
        assertEquals(
            emptySet<String>(),
            quietExcludedNotInstalledPackages(
                wantedPackages = listOf("com.example.c"),
                installedPackages = emptySet(),
                presenceByPackage = presence,
            ),
        )
    }

    @Test
    fun onlyPermissionRecordOwesRestoreLeftoverClearsDirectly() {
        // b holds only networking/enabled records (in the
        // any-record set, not the permission set): its
        // silence never reached its commands, so it owes no
        // restore even unreadable, never enters the engine,
        // and its leftover records clear directly instead of
        // blocking 全部恢复 or a delete until the package
        // reads again and Shizuku is up.
        val candidates = listOf(
            "com.example.a", "com.example.b",
            "com.example.c", "com.example.d",
        )
        val permissionRecords = setOf(
            "com.example.a", "com.example.c", "com.example.d",
        )
        val anyRecords = permissionRecords + "com.example.b"
        val presence = mapOf(
            "com.example.a" to QuietPackagePresence.Unreadable,
            "com.example.b" to QuietPackagePresence.Unreadable,
            "com.example.c" to QuietPackagePresence.NotInstalled,
            "com.example.d" to QuietPackagePresence.Installed,
        )
        // a: permission-recorded and unreadable, still owes.
        // c: proven absent, owes nothing. d: selected, runs.
        assertEquals(
            setOf("com.example.a"),
            quietOwingRestorePackages(
                candidatePackages = candidates,
                selectedPackages = setOf("com.example.d"),
                permissionRecordPackages = permissionRecords,
                presenceByPackage = presence,
            ),
        )
        assertEquals(
            setOf("com.example.b"),
            quietLeftoverRecordsToClear(
                candidatePackages = candidates,
                permissionRecordPackages = permissionRecords,
                anyRecordPackages = anyRecords,
            ),
        )
        // Same judgement for a single delete/restore:
        // unreadable with only leftover records deletes
        // directly; with a permission record it still owes.
        assertFalse(
            quietCustomDeleteNeedsRestore(
                QuietPackagePresence.Unreadable,
                hasPermissionRecord = false,
            ),
        )
        assertTrue(
            quietCustomDeleteNeedsRestore(
                QuietPackagePresence.Unreadable,
                hasPermissionRecord = true,
            ),
        )
    }

    @Test
    fun summaryNotesNameExcludedPresetSystemAndChain() {
        // Excluded wanted components: no full success, and
        // the summary names them.
        assertNull(quietExcludedSummaryNote(0))
        assertTrue(
            quietExcludedSummaryNote(2)!!
                .contains("2 个已开启的组件未能静默"),
        )
        // Preset system identity: deliberately skipped, does
        // not block overall success (the circle counts it the
        // same way), and the summary names the skip instead
        // of counting it as silenced.
        assertNull(quietPresetSystemSkippedSummaryNote(0))
        val presetNote = quietPresetSystemSkippedSummaryNote(1)!!
        assertTrue(presetNote.contains("系统身份"))
        assertTrue(presetNote.contains("已跳过"))
        assertTrue(presetNote.contains("不计入静默数量"))
        // Chain3 pre-opened for a DENY restore that still
        // failed: not rolled back, effect stated; an
        // unconfirmed read-back is worded as unconfirmed.
        val opened = quietChainOpenedNotRolledBackNote(true)
        assertTrue(opened.contains("已打开且未回滚"))
        assertTrue(opened.contains("其他被限制应用"))
        for (chain in listOf(false, null)) {
            val note = quietChainOpenedNotRolledBackNote(chain)
            assertTrue(note.contains("回读未确认打开"))
            assertTrue(note.contains("未回滚"))
        }
    }

    @Test
    fun restoreChainOpenedButStillFailsIsNotRolledBack() {
        // DENY original, chain3 off: the restore pre-opens
        // chain3, then the networking restore command fails
        // and the read-back cannot confirm. The switch stays
        // open (no rollback command), the record stays, and
        // the log states the standing global effect instead
        // of leaving it silent.
        val device = FakeDevice()
        device.chainEnabled = false
        device.networking[app.packageName] = true
        device.granted[app.packageName] =
            mutableSetOf("android.permission.SEND_SMS")
        device.failOn += listOf(
            "cmd", "connectivity",
            "set-package-networking-enabled", "false",
            app.packageName,
        )
        val records = FakeRecords()
        records.map[app.packageName] =
            setOf("android.permission.SEND_SMS")
        records.networking[app.packageName] = NetworkingState.DENY
        records.enabled[app.packageName] = true
        val report = QuietEngine(
            device.executor(), records,
        ).restore(listOf(app))

        assertTrue(device.chainEnabled)
        assertFalse(
            device.commands.any {
                it == listOf(
                    "cmd", "connectivity",
                    "set-chain3-enabled", "false",
                )
            },
        )
        assertTrue(
            report.steps.any {
                it.action == "恢复确认" && !it.success
            },
        )
        assertTrue(
            report.steps.any {
                it.action == "联网限制总开关未回滚" &&
                    !it.success &&
                    it.detail.contains("已打开且未回滚") &&
                    it.detail.contains("其他被限制应用")
            },
        )
        // Record kept for the retry.
        assertEquals(
            setOf("android.permission.SEND_SMS"),
            records.get(app.packageName),
        )
        assertEquals(
            NetworkingState.DENY,
            records.getNetworking(app.packageName),
        )
    }

    @Test
    fun benignStderrLineMustBeTheWholeLine() {
        // Zero-count summary alone is benign.
        assertTrue(
            CommandResult(0, "", "0 errors").succeeded,
        )
        assertTrue(
            CommandResult(0, "", "failed: 0").succeeded,
        )
        // A real failure after the benign head is not
        // swallowed by dropping the whole line.
        assertFalse(
            CommandResult(0, "", "0 errors, 1 failed").succeeded,
        )
        assertFalse(
            CommandResult(
                0, "", "errors: 0\ncommand failed",
            ).succeeded,
        )
        // Stream-timeout marker is a failure even at exit 0.
        assertFalse(
            CommandResult(
                0, "", "__DUSTSKIP_STREAM_TIMEOUT__",
            ).succeeded,
        )
    }
    @Test
    fun noResultNeverListsRedFailuresAndRecheckKeepsLast() {
        fun snapshot(
            checking: Boolean,
            hasCheckResult: Boolean,
        ) = CarrierQuietUiSnapshot(
            enabled = true,
            chainEnabled = null,
            checking = checking,
            hasCheckResult = hasCheckResult,
            targets = listOf(
                CarrierQuietTargetUi(
                    packageName = "com.example.carrier",
                    note = "运营商组件",
                    installed = true,
                    state = CarrierQuietTargetState.Unknown,
                ),
            ),
        )
        // Page just opened, first check not done: no red
        // list, not partial (home row same rule).
        val first = snapshot(checking = true, hasCheckResult = false)
        assertTrue(first.failedItems.isEmpty())
        assertFalse(first.showPartial)
        // Recheck running over a last result: the last
        // result stays whole, red list included, so the
        // page does not flash it away and back.
        val recheck = snapshot(checking = true, hasCheckResult = true)
        assertTrue(recheck.failedItems.isNotEmpty())
        assertEquals("联网限制总开关", recheck.failedItems.first().name)
        // Completed check that really found the chain
        // unreadable: red list names it.
        val done = snapshot(checking = false, hasCheckResult = true)
        assertTrue(done.failedItems.isNotEmpty())
        assertEquals("联网限制总开关", done.failedItems.first().name)
    }

}
