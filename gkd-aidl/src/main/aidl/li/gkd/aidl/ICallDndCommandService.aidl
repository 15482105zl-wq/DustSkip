package li.gkd.aidl;

/**
 * Command executor for the call do-not-disturb feature, running in the
 * Shizuku user-service process with shell/root identity.
 *
 * The command list is fixed inside the service implementation; callers
 * cannot pass arbitrary command strings. Probe phase exposes read-only
 * diagnostics only: nothing here changes phone state.
 */
interface ICallDndCommandService {
    /** Runs the fixed read-only probe commands, returns a JSON array string. */
    String runProbe() = 1;
    void destroy() = 16777114;
}
