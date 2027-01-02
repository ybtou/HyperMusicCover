// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 Lewewe (HyperMusicCover-Enhanced, https://github.com/Lewewe/HyperMusicCover-Enhanced)
// Developed with the assistance of OpenAI Codex.
// Ported to HyperMusicCover as com.os4.musiccover.island: the same OEM binder binding and
// blend capture; the liquid-glass dress hook is not part of this fork and is left out.
package com.os4.musiccover.island

import android.view.View
import com.os4.musiccover.Xp
import java.lang.reflect.Method
import java.util.WeakHashMap

/** Ask the OEM binder to select today's material, not replay a previous shade/AOD effect. */
internal object NativeNotificationMaterial {
    private class Binding(val method: Method, val args: Array<Any?>) {
        var refreshes = 0
    }
    private val bindings = WeakHashMap<View, Binding>()
    private val blendColors = WeakHashMap<View, IntArray>()
    private val blendFactors = WeakHashMap<View, Float>()
    private var blendSetter: Method? = null
    private var refreshing = false

    fun install(loader: ClassLoader) {
        runCatching {
            val compat = Xp.findClass("com.miui.systemui.util.MiBlurCompat", loader)
            blendSetter = compat.getDeclaredMethod("setMiBackgroundBlendColors",
                View::class.java, IntArray::class.java, Float::class.javaPrimitiveType).apply { isAccessible = true }
            val util = Xp.findClass("com.android.systemui.statusbar.notification.utils.NotificationUtil", loader)
            Xp.hookAll("sysui.spread.blend_capture", util, "applyElementViewBlend") { chain ->
                val bg = chain.args.filterIsInstance<View>().firstOrNull()
                val colors = chain.args.filterIsInstance<IntArray>().firstOrNull()
                val result = chain.proceed()
                if (bg != null && colors != null && bg.javaClass.name.contains("NotificationBackgroundView")) {
                    // Record the OEM palette and blend mode, not the pill's tint.
                    blendColors[bg] = colors.copyOf()
                    blendFactors.remove(bg)
                }
                result
            }
        }.onFailure { Xp.w("MCNativeMaterial: blend capture unavailable: $it") }
        runCatching {
            val binder = Xp.findClass(
                "com.android.systemui.statusbar.notification.style.view.ExpandableNotificationRowViewBinder", loader)
            val name = "bindInternal\$updateEffect"
            val method = binder.declaredMethods.first { it.name == name && it.parameterTypes.size == 5 }
                .apply { isAccessible = true }
            Xp.hookAll("sysui.spread.material_bind", binder, name) { chain ->
                val row = chain.args.getOrNull(1) as? View
                if (!refreshing && row != null) {
                    val args = chain.args.toTypedArray()
                    // Do not retain the row itself through a weak map's value.
                    args[1] = null
                    bindings[row] = Binding(method, args)
                }
                chain.proceed()
            }
        }.onFailure { Xp.w("MCNativeMaterial: native binder unavailable: $it") }
    }

    /** The OEM API scales each blend colour's alpha while preserving its RGB and blend mode. */
    fun fadeBlend(view: View, amount: Float) {
        val colors = blendColors[view] ?: return
        val setter = blendSetter ?: return
        val factor = amount.coerceIn(0f, 1f)
        if (blendFactors[view] == factor) return
        runCatching {
            setter.invoke(null, view, colors, factor)
            blendFactors[view] = factor
        }.onFailure { Xp.w("MCNativeMaterial: blend fade failed: $it") }
    }

    /** Re-evaluate native keyguard/night/glass state only at ownership boundaries. */
    fun restore(row: View): Boolean {
        if (refreshing || MiniPlayerScene.aodActive || !row.isAttachedToWindow) return false
        val binding = bindings[row] ?: return false
        val key = binding.args[2] ?: return false
        val oldKey = runCatching { Xp.getObjectField(key, "element") }.getOrNull()
        refreshing = true
        return try {
            // Clear only the binder's EffectKey cache. Its normal update then computes
            // the appropriate material from the current platform flows and theme context.
            Xp.setObjectField(key, "element", null)
            val args = binding.args.copyOf().also { it[1] = row }
            binding.method.invoke(null, *args)
            binding.refreshes++
            true
        } catch (error: Throwable) {
            runCatching { Xp.setObjectField(key, "element", oldKey) }
            Xp.w("MCNativeMaterial: native row rebind failed: $error")
            false
        } finally { refreshing = false }
    }
}
