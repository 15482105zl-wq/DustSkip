package com.dustan.skipread.quiet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import li.gkd.app.ui.settings.CarrierQuietTargetState
import li.gkd.app.ui.settings.CarrierQuietTargetUi
import li.gkd.app.ui.settings.CarrierQuietUiSnapshot

/**
 * Carrier-quiet core tests, ported from DQuiet and adapted to the two
 * known carrier packages. Covers the engine round trip, parsers,
 * command allow-list, config parsing and status derivation.
 */
class QuietTest {

    private class FakeRecords : PermissionRecords {
        val map = mutableMapOf<String, Set<String>>()
        override fun get(packageName: String): Set<String>? = map[packageName]
        override fun putIfAbsent(
            packageName: String,
            granted: Set<String>,
        ): Set<String> = map.getOrPut(packageName) { granted }
        override fun clear(packageName: String) {
            map.remove(packageName)
        }
    }

    private class FakeDevice {
        val commands = mutableListOf<List<String>>()
        var chainEnabled = false
        val networking = mutableMapOf<String, Boolean>()
        val granted = mutableMapOf<String, MutableSet<String>>()
        val running = mutableSetOf<String>()
        val failOn = mutableSetOf<List<String>>()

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
                    granted.getOrPut(command[4]) { mutableSetOf() }
                        .add(command[5])
                    CommandResult(0, "", "")
                }
                command[0] == "am" -> {
                    running.remove(command[4])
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
                        "Package [$pkg]:\n  User 0: installed=true\n" +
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
    fun restoreWithoutRecordOnlyOpensNetworking() {
        val device = FakeDevice()
        device.networking[app.packageName] = false
        val engine = QuietEngine(device.executor(), FakeRecords())

        engine.restore(listOf(app))
        assertEquals(true, device.networking[app.packageName])
        assertFalse(device.commands.any { it[0] == "pm" })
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
        // chain3 can never be turned off through this feature.
        assertFalse(
            QuietValidator.isAllowed(
                listOf("cmd", "connectivity", "set-chain3-enabled", "false"),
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
    fun rerunGateMergesDuplicateTriggers() {
        val gate = QuietRerunGate()
        assertFalse(gate.isRunning)
        // First trigger (binder) wins; polling/manual duplicates
        // while it runs are dropped, not queued.
        assertTrue(gate.tryAcquire())
        assertTrue(gate.isRunning)
        assertFalse(gate.tryAcquire())
        assertFalse(gate.tryAcquire())
        gate.release()
        assertFalse(gate.isRunning)
        // After it finishes, a later Shizuku start can run again.
        assertTrue(gate.tryAcquire())
        gate.release()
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
}
