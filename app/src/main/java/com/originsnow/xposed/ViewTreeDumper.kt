package com.originsnow.xposed

import android.appwidget.AppWidgetHostView
import android.content.Context
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.originsnow.config.ConfigKeys
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ViewTreeDumper {

    private const val MAX_DEPTH = 18
    private const val MAX_NODES = 600

    fun dumpDecorHierarchy(context: Context, root: ViewGroup, overlayToSkip: View?) {
        val sb = StringBuilder(16 * 1024)
        val loc = IntArray(2)
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        sb.appendLine("=== OriginSnow Launcher View Tree Dump ($timestamp) ===")
        sb.appendLine("Root=${root.javaClass.name} size=${root.width}x${root.height} density=${root.resources.displayMetrics.density}")

        var count = 0

        fun traverse(view: View, depth: Int) {
            if (depth > MAX_DEPTH || count >= MAX_NODES) return
            if (view === overlayToSkip) return
            if (view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return

            count++
            view.getLocationOnScreen(loc)
            val l = loc[0]
            val t = loc[1]
            val r = l + view.width
            val b = t + view.height

            val indent = "  ".repeat(depth)
            val clsName = view.javaClass.name
            val superName = view.javaClass.superclass?.simpleName ?: "Object"
            val idName = resolveViewIdName(view)
            val hasBg = view.background != null && (runCatching { view.background.alpha }.getOrDefault(255) > 0)

            sb.append(indent)
            sb.append(clsName)
            sb.append(" (super=").append(superName).append(")")
            if (idName != null) {
                sb.append(" id=").append(idName)
            }
            sb.append(" bounds=[").append(l).append(',').append(t).append(',').append(r).append(',').append(b).append(']')
            sb.append(" a=").append(String.format(Locale.US, "%.2f", view.alpha))
            sb.append(" sc=").append(String.format(Locale.US, "%.2f/%.2f", view.scaleX, view.scaleY))
            sb.append(" bg=").append(hasBg)
            if (view.clipToOutline) {
                sb.append(" clipOutline=true")
            }

            if (view is TextView) {
                val topDrawable = view.compoundDrawablesRelative[1] ?: view.compoundDrawables[1]
                if (topDrawable != null) {
                    val db = topDrawable.bounds
                    sb.append(" topDr=[")
                        .append(db.left).append(',').append(db.top).append(',')
                        .append(db.right).append(',').append(db.bottom)
                        .append(" intr=").append(topDrawable.intrinsicWidth).append('x').append(topDrawable.intrinsicHeight)
                        .append(" padT=").append(view.paddingTop)
                        .append(" cPadT=").append(view.compoundPaddingTop)
                        .append(']')
                }
            }

            if (view is AppWidgetHostView) {
                sb.append(" appWidgetId=").append(view.appWidgetId)
            }

            sb.appendLine()

            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    traverse(view.getChildAt(i), depth + 1)
                }
            }
        }

        traverse(root, 0)
        sb.appendLine("=== End Dump (nodes=$count) ===")

        val fullDump = sb.toString()

        // Write line-by-line to Logcat under OriginSnowDump so nothing is truncated by 4KB buffer
        fullDump.lineSequence().forEach { line ->
            Log.i(ConfigKeys.DUMP_LOG_TAG, line)
        }

        // Also persist a copy in launcher cache for adb pull convenience
        runCatching {
            val outFile = File(context.cacheDir, "originsnow_view_dump.txt")
            outFile.writeText(fullDump)
            Log.i(ConfigKeys.DUMP_LOG_TAG, "Saved dump file to: ${outFile.absolutePath}")
        }.onFailure { err ->
            Log.w(ConfigKeys.DUMP_LOG_TAG, "Could not write dump file to cacheDir", err)
        }
    }

    private fun resolveViewIdName(view: View): String? {
        val id = view.id
        if (id == View.NO_ID || (id ushr 24) == 0) return null
        return runCatching { view.resources.getResourceEntryName(id) }.getOrNull()
    }
}
