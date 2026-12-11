package ai.hybrid.commandcenter.androidbridge

import android.content.Context

/** Root means UID 0, either supplied by Shizuku or directly by su. */
class PrivilegedShellTool(context: Context) : ShellCommandTool(
    context, "root.shell", setOf(BridgeTransport.SHIZUKU_ROOT, BridgeTransport.ROOT),
    "Выполнить Shell-команду с UID 0 через Shizuku Root или su. Для прямого su укажи backend=root."
)

class ShizukuShellTool(context: Context) : ShellCommandTool(
    context, "shizuku.shell", setOf(BridgeTransport.SHIZUKU_ADB, BridgeTransport.SHIZUKU_ROOT),
    "Выполнить Shell-команду через работающий Shizuku. UID сервера определяет уровень: ADB Shell или Root."
)

class TermuxTool(context: Context) : ShellCommandTool(
    context, "termux.exec", setOf(BridgeTransport.TERMUX),
    "Выполнить bash-команду в установленном Termux через RUN_COMMAND. Доступны его установленные Python, bash и другие пакеты."
)
