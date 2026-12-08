// NEXUS Shizuku UserService: executes owner-approved shell text using the
// actual UID granted by the active Shizuku server (ADB Shell or Root).
package ai.hybrid.commandcenter.androidbridge;

interface INexusPrivilegedService {
    /** Execute arbitrary shell command text using the UserService's actual UID. */
    String runCommand(String commandLine, long timeoutSeconds) = 1;

    void destroy() = 16777114;
}
