package com.egor.micboost.core

import android.content.Context
import com.egor.micboost.model.AlsaCardInfo
import com.egor.micboost.model.AlsaControlInfo
import com.egor.micboost.model.AlsaTargetPlan
import java.io.File
import kotlin.math.min
import kotlin.math.roundToLong
import org.json.JSONObject

object AlsaBridge {
    private val EXTRA_FORBIDDEN_NAME_TOKENS = listOf(
        "rx", "spk", "speaker", "ear", "rcv", "receiver", "hph", "headphone",
        "headset", "playback", "sidetone", "call", "incall", "voip", "bt",
        "sco", "fm", "a2dp", "hdmi", "usb", "comp", "eq", "iir", "biquad"
    )

    fun binaryPath(context: Context): String? {
        val nativeDir = context.applicationInfo.nativeLibraryDir ?: return null
        val file = File(nativeDir, "libmicctl.so")
        return if (file.exists()) file.absolutePath else null
    }

    fun parseProbeJson(json: String): List<AlsaCardInfo> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val cardsArr = root.optJSONArray("cards") ?: return emptyList()
        val cards = mutableListOf<AlsaCardInfo>()
        for (i in 0 until cardsArr.length()) {
            val cObj = cardsArr.optJSONObject(i) ?: continue
            val ctlsArr = cObj.optJSONArray("controls")
            val ctls = mutableListOf<AlsaControlInfo>()
            if (ctlsArr != null) {
                for (j in 0 until ctlsArr.length()) {
                    val ctlObj = ctlsArr.optJSONObject(j) ?: continue
                    val valsArr = ctlObj.optJSONArray("values")
                    val values = mutableListOf<Long>()
                    if (valsArr != null) {
                        for (k in 0 until valsArr.length()) {
                            values += valsArr.optLong(k, 0L)
                        }
                    }
                    ctls += AlsaControlInfo(
                        numid = ctlObj.optInt("numid"),
                        name = ctlObj.optString("name"),
                        candidate = ctlObj.optBoolean("candidate"),
                        min = ctlObj.optLong("min"),
                        max = ctlObj.optLong("max"),
                        step = ctlObj.optLong("step"),
                        count = ctlObj.optInt("count", values.size),
                        values = values,
                        hasTlv = ctlObj.optBoolean("hasTlv"),
                        minDbX100 = ctlObj.optInt("minDbX100"),
                        stepDbX100 = ctlObj.optInt("stepDbX100"),
                        maxDbX100 = ctlObj.optInt("maxDbX100"),
                    )
                }
            }
            cards += AlsaCardInfo(
                card = cObj.optInt("card"),
                id = cObj.optString("id"),
                name = cObj.optString("name"),
                totalControls = cObj.optInt("totalControls", ctls.size),
                controls = ctls,
            )
        }
        return cards
    }

    fun probe(context: Context, includeAll: Boolean = false): List<AlsaCardInfo> {
        val bin = binaryPath(context) ?: return emptyList()
        val arg = if (includeAll) " --all" else ""
        val res = RootShell.run("\"$bin\" probe$arg")
        if (!res.ok || res.stdout.isBlank()) return emptyList()
        return parseProbeJson(res.stdout)
    }

    fun computeTargetValues(ctl: AlsaControlInfo, boostDb: Int): List<Long> {
        if (boostDb <= 0 || ctl.values.isEmpty()) return ctl.values
        val delta: Long = when {
            ctl.hasTlv && ctl.stepDbX100 > 0 -> {
                val rawSteps = ((boostDb * 100.0) / ctl.stepDbX100.toDouble()).roundToLong()
                rawSteps.coerceAtLeast(1L)
            }
            else -> {
                val span = (ctl.max - ctl.min).coerceAtLeast(1L)
                val lower = ctl.name.lowercase()
                when {
                    lower.contains("digital") && span >= 120 -> (boostDb * 2).toLong()
                    span >= 120 -> (boostDb * 2).toLong()
                    span >= 60 -> boostDb.toLong()
                    else -> ((boostDb.toFloat() / 24f) * (span * 0.55f)).roundToLong().coerceAtLeast(1L)
                }
            }
        }
        return ctl.values.map { current ->
            min(current + delta, ctl.max).coerceAtLeast(ctl.min)
        }
    }

    fun buildTargetPlan(
        cards: List<AlsaCardInfo>,
        boostDb: Int,
        xmlDictationControlHints: Set<String>,
        xmlCallExclusiveControls: Set<String>,
    ): List<AlsaTargetPlan> {
        if (cards.isEmpty() || boostDb <= 0) return emptyList()
        val hintsLower = xmlDictationControlHints.map { it.lowercase() }.toSet()
        val callOnlyLower = xmlCallExclusiveControls.map { it.lowercase() }.toSet()

        val plans = mutableListOf<AlsaTargetPlan>()
        for (card in cards) {
            val matchedByXml = card.controls.filter { ctl ->
                val l = ctl.name.lowercase()
                l in hintsLower && l !in callOnlyLower && !isForbiddenControlName(l)
            }

            if (matchedByXml.isNotEmpty()) {
                for (ctl in matchedByXml) {
                    val targetVals = computeTargetValues(ctl, boostDb)
                    if (targetVals != ctl.values) {
                        plans += AlsaTargetPlan(card.card, ctl, ctl.values, targetVals, "XML-профиль диктовки")
                    }
                }
            } else {
                val fallback = card.controls.filter { ctl ->
                    val l = ctl.name.lowercase()
                    ctl.candidate && l !in callOnlyLower && !isForbiddenControlName(l)
                }
                for (ctl in fallback) {
                    val targetVals = computeTargetValues(ctl, boostDb)
                    if (targetVals != ctl.values) {
                        plans += AlsaTargetPlan(card.card, ctl, ctl.values, targetVals, "ALSA-кандидат захвата")
                    }
                }
            }
        }
        return plans
    }

    private fun isForbiddenControlName(lowerName: String): Boolean =
        EXTRA_FORBIDDEN_NAME_TOKENS.any { lowerName.contains(it) }

    fun applyPlan(
        context: Context,
        plans: List<AlsaTargetPlan>,
        useBoosted: Boolean,
        session: PersistentRootSession? = null,
    ): Boolean {
        if (plans.isEmpty()) return false
        val bin = binaryPath(context) ?: return false
        var allOk = true
        for ((card, cardPlans) in plans.groupBy { it.card }) {
            val payload = cardPlans.joinToString("\n") { plan ->
                val vals = if (useBoosted) plan.boostedValues else plan.originalValues
                "${plan.control.name}\t${vals.joinToString(",")}"
            }
            val cmd = "\"$bin\" apply-stdin $card"
            val res = if (session != null) {
                session.execCommandWithStdin(cmd, payload)
            } else {
                RootShell.runCommandWithStdin(cmd, payload)
            }
            if (!res.ok) allOk = false
        }
        return allOk
    }
}
