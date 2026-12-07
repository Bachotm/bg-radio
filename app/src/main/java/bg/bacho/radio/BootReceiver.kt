package bg.bacho.radio

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch

/**
 * Пуска последната станция след стартиране на устройството.
 * До Android 14 свири директно във фонов режим.
 * От Android 15 системата не позволява това, затова отваряме приложението
 * (нужно е разрешение „Показване върху други приложения“).
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                val prefs = Prefs(app)
                if (!prefs.settings.first().autoplayBoot) return@launch
                val station = prefs.lastStation.first() ?: return@launch

                if (Build.VERSION.SDK_INT < 35) {
                    val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
                    val controller = MediaController.Builder(app, token).buildAsync().await()
                    controller.setMediaItem(station.toMediaItem())
                    controller.prepare()
                    controller.play()
                    // изчакваме да тръгне, преди да пуснем връзката
                    var n = 0
                    while (controller.playbackState != Player.STATE_READY && n++ < 16) delay(500)
                    controller.release()
                } else if (Settings.canDrawOverlays(app)) {
                    app.startActivity(
                        Intent(app, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            .putExtra(MainActivity.EXTRA_BOOT, true)
                    )
                }
            } catch (e: Exception) {
                Log.w("BgRadio", "Автоматичното пускане не успя", e)
            } finally {
                pending.finish()
            }
        }
    }
}
