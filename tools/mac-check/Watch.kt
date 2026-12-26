package dev.streamdl.app.desktop.mac

import java.awt.AWTEvent
import java.awt.KeyboardFocusManager
import java.awt.Toolkit
import java.awt.event.KeyEvent

/** Only in the check: what has the keys, once a second. */
internal object Watch {
    fun start() {
        Toolkit.getDefaultToolkit().addAWTEventListener({ e -> println("EVENT ${(e as KeyEvent).paramString().take(70)} -> ${e.component.javaClass.simpleName}") }, AWTEvent.KEY_EVENT_MASK)
        Toolkit.getDefaultToolkit().addAWTEventListener({ e -> val m = e as java.awt.event.MouseEvent; println("MOUSE ${m.id} ${m.xOnScreen},${m.yOnScreen} -> ${javax.swing.SwingUtilities.getWindowAncestor(m.component)?.javaClass?.simpleName}") }, AWTEvent.MOUSE_MOTION_EVENT_MASK or AWTEvent.MOUSE_EVENT_MASK)
        Thread {
            var last = ""
            var seen: List<Any>? = null
            while (true) {
                Thread.sleep(250)
                Cocoa.onMain {
                    val app = Cocoa.pointer(Cocoa.type("NSApplication"), "sharedApplication")!!
                    val main = java.awt.Window.getWindows().firstNotNullOfOrNull { it as? androidx.compose.ui.awt.ComposeWindow }
                    if (seen == null && main?.isShowing == true) {
                        val window = com.sun.jna.Pointer(main.windowHandle)
                        seen = listOf("WillEnterFullScreen", "DidEnterFullScreen", "WillExitFullScreen", "DidExitFullScreen", "DidMiniaturize", "DidResize", "DidDeminiaturize", "WillClose").map { n -> Cocoa.Observer(window, "NSWindow${n}Notification") { val r = Cocoa.rect(window, "frame"); println("NOTE $n ${r.x},${r.y} ${r.width}x${r.height} zoomed ${Cocoa.flag(window, "isZoomed")}"); if (r.height == 677.0 || r.height == 684.0) println(Cocoa.pointer(Cocoa.pointer(Cocoa.type("NSThread"), "callStackSymbols")!!, "description")!!.let { Cocoa.pointer(it, "UTF8String")!!.getString(0) }.lines().filter { "libffi" !in it && "jna" !in it && "libjvm" !in it }.joinToString("\n").take(6000)) } }
                    }
                    val toggle = java.io.File(System.getenv("RUNNER_TEMP"), "toggle")
                    if (toggle.delete()) Cocoa.send(com.sun.jna.Pointer(main!!.windowHandle), "toggleFullScreen:", null)
                    fun name(what: String) = Cocoa.pointer(app, what)?.let { w -> Cocoa.pointer(w, "className")!!.let { Cocoa.pointer(it, "UTF8String")!!.getString(0) } + " " + Cocoa.long(w, "windowNumber") + " level " + Cocoa.long(w, "level") + " full " + (Cocoa.long(w, "styleMask") and (1L shl 14) != 0L) }
                    val f = KeyboardFocusManager.getCurrentKeyboardFocusManager()
                    val now = "KEYS active ${Cocoa.flag(app, "isActive")} key ${name("keyWindow")} main ${name("mainWindow")} java ${f.focusedWindow?.javaClass?.simpleName} ${f.focusOwner?.javaClass?.simpleName}"
                    if (now != last) println("${System.currentTimeMillis() % 1000000} $now")
                    last = now
                }
            }
        }.apply { isDaemon = true }.start()
    }
}
