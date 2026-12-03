package com.xviz.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

object Presets {
    private const val PREF = "xviz_presets"

    private fun base(vararg kv: Pair<Int, Float>): FloatArray {
        val a = FloatArray(PDEFS.size) { PDEFS[it].def }
        for ((k, v) in kv) a[k] = v
        return a
    }

    val builtIn: LinkedHashMap<String, FloatArray> = linkedMapOf(
        "NCS Circle" to base(),
        "Neon Bars" to base(P.MODE to 1f, P.BARS to 96f, P.C1 to 0xFF2D95.toFloat(), P.C2 to 0x00E5FF.toFloat(), P.GRAD to 1f, P.AMP to 0.2f, P.GLOW to 1.5f),
        "Filled Pulse" to base(P.MODE to 2f, P.C1 to 0x00C8FF.toFloat(), P.C2 to 0xB400FF.toFloat(), P.GRAD to 1f, P.AMP to 0.18f, P.OPACITY to 0.85f),
        "Dot Ring" to base(P.MODE to 3f, P.BARS to 72f, P.THICK to 16f, P.C1 to 0xFFD400.toFloat(), P.C2 to 0xFF3D00.toFloat(), P.GRAD to 3f),
        "Line Spectrum" to base(P.MODE to 4f, P.BARS to 64f, P.BAR_W to 0.55f, P.C1 to 0x00FFB0.toFloat(), P.C2 to 0x0080FF.toFloat(), P.GRAD to 3f, P.POS_Y to -0.1f, P.AMP to 0.2f),
        "Wave Line" to base(P.MODE to 5f, P.THICK to 8f, P.C1 to 0xFF4DFF.toFloat(), P.C2 to 0x4DFFFF.toFloat(), P.GRAD to 1f, P.AMP to 0.12f),
        "Rainbow Ring" to base(P.MODE to 1f, P.GRAD to 4f, P.GSPEED to 0.25f, P.SPIN to 20f, P.BARS to 128f, P.BAR_W to 0.5f),
        "Particle Storm" to base(P.P_ON to 1f, P.P_COUNT to 220f, P.GLOW to 1.4f, P.C1 to 0x33CCFF.toFloat(), P.SHAKE to 0.004f, P.FLASH to 0.12f),
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun toJson(name: String, v: FloatArray): JSONObject {
        val o = JSONObject(); o.put("name", name)
        val p = JSONObject()
        for (d in PDEFS) p.put(d.key, v[d.id].toDouble())
        o.put("params", p)
        o.put("text", Store.textStr)
        return o
    }
    fun fromJson(o: JSONObject): Pair<String, FloatArray> {
        val a = FloatArray(PDEFS.size) { PDEFS[it].def }
        val p = o.getJSONObject("params")
        for (d in PDEFS) if (p.has(d.key)) a[d.id] = p.getDouble(d.key).toFloat()
        if (o.has("text")) Store.textStr = o.getString("text")
        return o.optString("name", "Imported") to a
    }

    fun userNames(ctx: Context): List<String> {
        val arr = JSONArray(prefs(ctx).getString("list", "[]"))
        return (0 until arr.length()).map { arr.getJSONObject(it).getString("name") }
    }
    fun loadUser(ctx: Context, name: String): FloatArray? {
        val arr = JSONArray(prefs(ctx).getString("list", "[]"))
        for (i in 0 until arr.length()) { val o = arr.getJSONObject(i); if (o.getString("name") == name) return fromJson(o).second }
        return null
    }
    fun saveUser(ctx: Context, name: String, v: FloatArray) {
        val arr = JSONArray(prefs(ctx).getString("list", "[]"))
        val out = JSONArray()
        for (i in 0 until arr.length()) { val o = arr.getJSONObject(i); if (o.getString("name") != name) out.put(o) }
        out.put(toJson(name, v))
        prefs(ctx).edit().putString("list", out.toString()).apply()
    }
    fun deleteUser(ctx: Context, name: String) {
        val arr = JSONArray(prefs(ctx).getString("list", "[]"))
        val out = JSONArray()
        for (i in 0 until arr.length()) { val o = arr.getJSONObject(i); if (o.getString("name") != name) out.put(o) }
        prefs(ctx).edit().putString("list", out.toString()).apply()
    }
}
