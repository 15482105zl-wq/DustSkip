package li.gkd.aidl;

/**
 * Command executor for the call do-not-disturb feature, running in the
 * Shizuku user-service process with shell/root identity.
 *
 * Callers cannot pass arbitrary command strings: execute() takes a fixed
 * operation name from a whitelist inside the service implementation, plus
 * a slot and one validated argument. Results come back as a JSON object
 * string with command, exitCode, stdout and stderr.
 */
interface ICallDndCommandService {
    /** Runs the fixed read-only probe commands, returns a JSON array string. */
    String runProbe() = 1;

    /**
     * Runs one whitelisted operation:
     * ims-disable, ims-enable, get-mask, set-mask (argument is the binary
     * mask), get-ims-service-device, get-ims-service-carrier,
     * pm-enable (argument is the package name), ims-registration.
     */
    String execute(String operation, int slot, String argument) = 2;

    void destroy() = 16777114;
}
