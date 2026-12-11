// NEXUS Shizuku UserService: executes owner-approved shell text using the
// actual UID granted by the active Shizuku server (ADB Shell or Root).
package ai.hybrid.commandcenter.androidbridge;
import android.os.ParcelFileDescriptor;

interface INexusPrivilegedService {
    /** Execute arbitrary shell command text using the UserService's actual UID. */
    String runCommand(String commandLine, long timeoutSeconds) = 1;
    /** Output travels over a pipe rather than the Binder transaction buffer. */
    ParcelFileDescriptor runCommandStream(String commandLine, long timeoutSeconds, int requiredUid) = 2;
    void cancelCommand() = 3;

    void destroy() = 16777114;
}
