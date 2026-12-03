// Car Home Android Auto (2026-12-02): cửa nối để Car Home (vn.carhome.launcher) hiện Android Auto trong khung của nó,
// giống hệt app CarPlay (vn.carhome.carplay): Car Home đưa Surface của khung, app vẽ hình Android Auto vào đó; chạm trên khung
// được chuyển sang điện thoại; khung đổi cỡ (3 nấc) thì báo điện thoại cỡ mới và nối lại.
// Phần còn lại của app là Open Headunit (AGPL-3.0, https://github.com/andreknieriem/open-headunit) — giữ nguyên giấy phép.
//
// Hợp đồng (giống vn.carhome.carplay.Link, Car Home giữ bản sao):
//   Car Home → app: REGISTER(replyTo) · SURFACE data{surface} · SURFACE_GONE · TOUCH arg1 0/1/2, arg2 = x<<16|y (0..10000)
//                   KEY arg1 · PANEL arg1 = rộng, arg2 = cao · NIGHT · UNREGISTER · POWER arg1 0 tắt / 1 bật
//   app → Car Home: STATE arg1 0 chưa có điện thoại / 1 đang nối / 2 đang chiếu, data{w, h (phần giao diện), cw, ch (cỡ khung
//                   hình đầy đủ, phần thừa ở phải / dưới), msg}
package com.andrerinas.openheadunit.carhome

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.os.SystemClock
import android.view.Surface
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.aap.protocol.messages.TouchEvent
import com.andrerinas.openheadunit.aap.protocol.messages.VideoFocusEvent
import com.andrerinas.openheadunit.aap.protocol.proto.Input
import com.andrerinas.openheadunit.connection.CommManager
import com.andrerinas.openheadunit.decoder.video.VideoSurfaceKind
import com.andrerinas.openheadunit.utils.AppLog
import com.andrerinas.openheadunit.utils.HeadUnitScreenConfig
import com.andrerinas.openheadunit.utils.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class CarHomeLinkService : Service() {

    companion object {
        const val REGISTER = 1; const val SURFACE = 2; const val SURFACE_GONE = 3; const val TOUCH = 4; const val KEY = 5
        const val PANEL = 6; const val NIGHT = 7; const val UNREGISTER = 8; const val POWER = 9
        const val STATE = 101
        const val ST_NONE = 0; const val ST_CONNECTING = 1; const val ST_STREAMING = 2

        /** Car Home đang giữ khung: KHÔNG tự mở màn chiếu riêng của Open Headunit (AapService xem cờ này). */
        @Volatile @JvmStatic var carHomeAttached = false

        /** Cỡ màn hình xe Qinggan (1920x720). Khung Car Home nhỏ hơn → phần còn lại coi như "lề" (inset) khi thoả thuận cỡ. */
        private const val DISPLAY_W = 1920
        private const val DISPLAY_H = 720
    }

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var client: Messenger? = null
    private var surface: Surface? = null
    private var panelW = 0
    private var panelH = 0
    private var lastState = -1
    private var lastMsg = ""

    private val component get() = App.provide(this)
    private val comm: CommManager get() = component.commManager

    private val me = Messenger(Handler(Looper.getMainLooper()) { m -> handle(m); true })

    override fun onBind(intent: Intent?): IBinder = me.binder

    override fun onCreate() {
        super.onCreate()
        val s = component.settings
        // Khung Car Home: toàn khung, cắm USB là tự nối (không cần mở màn hình của app)
        s.fullscreenMode = Settings.FullscreenMode.IMMERSIVE
        s.autoStartOnUsb = true
        scope.launch { comm.connectionState.collect { pushState() } }
        AppLog.i("CarHomeLink: sẵn sàng")
    }

    override fun onDestroy() {
        carHomeAttached = false
        scope.cancel()
        super.onDestroy()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        carHomeAttached = false
        detachSurface()
        client = null
        return false
    }

    private fun handle(m: Message) {
        when (m.what) {
            REGISTER -> { client = m.replyTo; carHomeAttached = true; lastState = -1; pushState() }
            UNREGISTER -> { carHomeAttached = false; detachSurface(); client = null }
            PANEL -> setPanel(m.arg1, m.arg2)
            SURFACE -> {
                val s: Surface? = m.data?.let { b -> b.classLoader = Surface::class.java.classLoader; b.getParcelable("surface") }
                attachSurface(s)
            }
            SURFACE_GONE -> detachSurface()
            TOUCH -> touch(m.arg1, m.arg2 ushr 16, m.arg2 and 0xFFFF)
            POWER -> if (m.arg1 == 0) {
                AppLog.i("CarHomeLink: Car Home tắt Android Auto")
                try { comm.disconnect(isUserExit = false) } catch (e: Exception) { AppLog.w("CarHomeLink: ngắt lỗi ${e.message}") }
            }
            KEY, NIGHT -> Unit // bản đầu: chưa dùng
        }
    }

    // ---------- cỡ khung ----------

    /**
     * Khung Car Home W x H: đặt "lề" sao cho vùng dùng được của màn xe đúng bằng khung (Open Headunit tự chọn cỡ chuẩn
     * 1280x720 / 1920x1080 nhỏ nhất chứa khung, phần thừa thành margin). Đang chiếu mà cỡ đổi → ngắt để điện thoại nối lại.
     */
    private fun setPanel(w: Int, h: Int) {
        if (w <= 0 || h <= 0 || (w == panelW && h == panelH)) return
        val changed = panelW > 0
        panelW = w; panelH = h
        val s = component.settings
        s.insetLeft = (DISPLAY_W - w).coerceAtLeast(0)
        s.insetTop = (DISPLAY_H - h).coerceAtLeast(0)
        s.insetRight = 0
        s.insetBottom = 0
        AppLog.i("CarHomeLink: khung ${w}x$h")
        if (changed && comm.connectionState.value is CommManager.ConnectionState.TransportStarted) {
            AppLog.i("CarHomeLink: đổi cỡ khung → nối lại điện thoại với cỡ mới")
            try { comm.disconnect(isUserExit = false) } catch (e: Exception) { AppLog.w("CarHomeLink: ngắt lỗi ${e.message}") }
        }
    }

    // ---------- hình ----------

    private fun attachSurface(s: Surface?) {
        if (s == null) return
        surface = s
        component.videoDecoder.setSurface(s, VideoSurfaceKind.TEXTURE_CONSUMER)
        requestFocus(true)
    }

    private fun detachSurface() {
        if (surface == null) return
        surface = null
        component.videoDecoder.setSurface(null)
        requestFocus(false)
    }

    private fun requestFocus(gain: Boolean) {
        if (comm.connectionState.value !is CommManager.ConnectionState.TransportStarted) return
        try { comm.send(VideoFocusEvent(gain = gain, unsolicited = true)) } catch (e: Exception) { AppLog.w("CarHomeLink: focus lỗi ${e.message}") }
    }

    // ---------- chạm ----------

    /** x, y: 0..10000 theo phần giao diện đang hiện (Car Home đã cắt lề). Android Auto vẽ ở góc trên trái khung hình. */
    private fun touch(a: Int, x: Int, y: Int) {
        if (comm.connectionState.value !is CommManager.ConnectionState.TransportStarted) return
        val uiW = HeadUnitScreenConfig.getNegotiatedWidth() - HeadUnitScreenConfig.getWidthMargin()
        val uiH = HeadUnitScreenConfig.getNegotiatedHeight() - HeadUnitScreenConfig.getHeightMargin()
        if (uiW <= 0 || uiH <= 0) return
        val px = (x / 10000f * (uiW - 1)).toInt()
        val py = (y / 10000f * (uiH - 1)).toInt()
        val action = when (a) {
            0 -> Input.TouchEvent.PointerAction.TOUCH_ACTION_DOWN
            1 -> Input.TouchEvent.PointerAction.TOUCH_ACTION_MOVE
            else -> Input.TouchEvent.PointerAction.TOUCH_ACTION_UP
        }
        comm.send(TouchEvent(SystemClock.elapsedRealtime(), action, px, py))
    }

    // ---------- trạng thái ----------

    private fun pushState() {
        val c = client ?: return
        val st = comm.connectionState.value
        val code: Int
        val msg: String
        when (st) {
            is CommManager.ConnectionState.TransportStarted -> { code = ST_STREAMING; msg = "" }
            is CommManager.ConnectionState.Disconnected, is CommManager.ConnectionState.Error ->
                { code = ST_NONE; msg = "Cắm điện thoại Android vào cổng USB của xe (đã cài Android Auto)" }
            else -> { code = ST_CONNECTING; msg = "Đang nối Android Auto…" }
        }
        if (code == ST_STREAMING && surface != null) requestFocus(true)
        if (code == lastState && msg == lastMsg && code != ST_STREAMING) return
        lastState = code; lastMsg = msg
        val m = Message.obtain(null, STATE, code, 0)
        val b = Bundle()
        val cw = HeadUnitScreenConfig.getNegotiatedWidth()
        val ch = HeadUnitScreenConfig.getNegotiatedHeight()
        b.putInt("w", cw - HeadUnitScreenConfig.getWidthMargin())
        b.putInt("h", ch - HeadUnitScreenConfig.getHeightMargin())
        b.putInt("cw", cw)
        b.putInt("ch", ch)
        b.putString("msg", msg)
        m.data = b
        try { c.send(m) } catch (e: RemoteException) { client = null; carHomeAttached = false }
    }
}
