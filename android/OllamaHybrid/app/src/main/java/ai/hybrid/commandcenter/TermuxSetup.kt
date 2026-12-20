package ai.hybrid.commandcenter

import ai.hybrid.commandcenter.androidbridge.TermuxTransport
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import ai.hybrid.commandcenter.ui.controls.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.hybrid.commandcenter.ui.Cyber
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal fun TermuxSetup() {
    val context = LocalContext.current
    var installed by remember { mutableStateOf(TermuxTransport.installed(context)) }
    var granted by remember { mutableStateOf(TermuxTransport.available(context)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                installed = TermuxTransport.installed(context)
                granted = TermuxTransport.available(context)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Инструменты ИИ · Shell / Shizuku / Root / Termux", color = Cyber.Text, fontSize = 14.sp)
        Text("Локальный ИИ выполняет команды из чата и голоса. Вывод и ошибки возвращаются ему автоматически.", color = Cyber.TextDim, fontSize = 12.sp)
        Text(if (installed) "Termux найден. Один раз включите allow-external-apps=true в ~/.termux/termux.properties. После этого termux.exec работает из чата."
            else "Termux не установлен. Встроенный Shell, Shizuku и Root работают без него.", color = Cyber.TextDim, fontSize = 12.sp)
        if (installed) OutlinedButton(onClick = { permission.launch(TermuxTransport.PERMISSION) }, enabled = !granted) {
            Text(if (granted) "Доступ к Termux выдан" else "Выдать системный доступ к Termux")
        }
    }
}
