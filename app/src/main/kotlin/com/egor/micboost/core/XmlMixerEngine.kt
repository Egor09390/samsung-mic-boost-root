package com.egor.micboost.core

import com.egor.micboost.model.ControlChange
import com.egor.micboost.model.XmlPatchOutcome
import java.io.StringReader
import java.io.StringWriter
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import kotlin.math.min
import kotlin.math.roundToInt
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource

object XmlMixerEngine {
    private val FORBIDDEN_CALL_TOKENS = listOf(
        "call", "incall", "voice-call", "voip", "comm", "communication",
        "bt-", "bluetooth", "sco", "headset", "headphone", "earpiece",
        "ear-", "rcv", "receiver", "speaker-", "spk", "playback",
        "hdmi", "usb", "a2dp", "fm-", "loopback", "sidetone", "telephony",
        "dual-mic-call", "nb-", "wb-", "swb-", "fb-", "tty"
    )

    private val DICTATION_PATH_TOKENS = listOf(
        "voice-rec", "voicerec", "voice_rec",
        "recognition", "gain-record", "gain-media", "gain-recognition",
        "record-mic", "rec-mic", "rec-main-mic", "rec-sub-mic", "rec-2mic", "rec-3mic",
        "recording", "bixby", "hotword", "sva", "soundtrigger",
        "media-mic", "media-main-mic", "media-sub-mic", "media-2mic", "media-3mic",
        "camcorder", "interview", "dictation", "asr"
    )

    private val GENERAL_MIC_PATH_TOKENS = listOf(
        "handset-mic", "handset-dmic", "handset-tmic", "handset-qmic",
        "main-mic", "sub-mic", "dmic", "amic", "adc", "mic"
    )

    private val FORBIDDEN_CTL_TOKENS = listOf(
        "switch", "mux", "select", "mode", "enable", "route", "filter", "hpf",
        "clock", "rate", "slot", "format", "rx", "spk", "ear", "rcv",
        "headphone", "hp ", "out", "playback", "sidetone", "comp", "delay",
        "ramp", "threshold", "hold", "attack", "release", "biquad", "eq"
    )

    private val GAIN_CTL_TOKENS = listOf("volume", "gain", "boost", "amp", "pga")

    fun isCallOrProtectedPath(pathName: String): Boolean {
        val p = pathName.lowercase()
        return FORBIDDEN_CALL_TOKENS.any { p.contains(it) }
    }

    fun isDictationPath(pathName: String): Boolean {
        val p = pathName.lowercase()
        if (isCallOrProtectedPath(p)) return false
        return DICTATION_PATH_TOKENS.any { p.contains(it) }
    }

    fun isGeneralMicPath(pathName: String): Boolean {
        val p = pathName.lowercase()
        if (isCallOrProtectedPath(p)) return false
        if (p.contains("out") || p.contains("play") || p.contains("ring")) return false
        return GENERAL_MIC_PATH_TOKENS.any { p.contains(it) }
    }

    fun isGainControl(ctlName: String): Boolean {
        val c = ctlName.lowercase()
        if (FORBIDDEN_CTL_TOKENS.any { c.contains(it) }) return false
        return GAIN_CTL_TOKENS.any { c.contains(it) }
    }

    fun computeBoostedValue(ctlName: String, oldVal: Int, boostDb: Int): Int {
        if (boostDb <= 0 || oldVal <= 0) return oldVal
        val c = ctlName.lowercase()
        return when {
            c.contains("digital") || oldVal in 125..191 -> min(oldVal + boostDb * 2, 191)
            c.contains("dec") || oldVal in 46..124 -> min(oldVal + boostDb, 124)
            c.contains("adc") && oldVal <= 20 -> min(oldVal + (boostDb * 0.6f).roundToInt(), 20)
            oldVal in 1..31 -> min(oldVal + (boostDb * 0.7f).roundToInt(), 31)
            else -> min(oldVal + boostDb, 255)
        }
    }

    fun patchXml(
        xml: String,
        boostDb: Int,
        includeGeneralMic: Boolean,
        protectSharedPaths: Boolean,
    ): XmlPatchOutcome {
        val doc = parseDocument(xml) ?: return XmlPatchOutcome(
            patchedXml = xml,
            changes = emptyList(),
            matchedPaths = emptySet(),
            skippedSharedPaths = emptySet(),
            availableMicPaths = emptyList(),
            dictationControlHints = emptySet(),
            callExclusiveControls = emptySet(),
        )

        val pathMap = collectTopLevelPaths(doc)
        val availableMicPaths = pathMap.keys.filter {
            !isCallOrProtectedPath(it) && (isDictationPath(it) || isGeneralMicPath(it))
        }

        // Resolve full inheritance graph for protected/call paths so shared sub-paths are never mutated blindly.
        val protectedSubpaths = mutableSetOf<String>()
        val callControls = linkedSetOf<String>()
        for ((name, _) in pathMap) {
            if (isCallOrProtectedPath(name)) {
                val reachable = collectReachablePathNames(name, pathMap)
                protectedSubpaths += reachable
                for (p in reachable) {
                    val el = pathMap[p] ?: continue
                    directControlElements(el).forEach { ctl ->
                        val ctlName = ctl.getAttribute("name")
                        if (ctlName.isNotBlank() && isGainControl(ctlName)) {
                            callControls += ctlName
                        }
                    }
                }
            }
        }

        val dictationHints = linkedSetOf<String>()
        for ((name, _) in pathMap) {
            if (isDictationPath(name)) {
                val reachable = collectReachablePathNames(name, pathMap) + name
                for (p in reachable) {
                    val el = pathMap[p] ?: continue
                    directControlElements(el).forEach { ctl ->
                        val ctlName = ctl.getAttribute("name")
                        val rawVal = ctl.getAttribute("value").toIntOrNull()
                        if (ctlName.isNotBlank() && rawVal != null && isGainControl(ctlName)) {
                            dictationHints += ctlName
                        }
                    }
                }
            }
        }
        val callExclusive = callControls - dictationHints

        if (boostDb <= 0) {
            return XmlPatchOutcome(
                patchedXml = xml,
                changes = emptyList(),
                matchedPaths = emptySet(),
                skippedSharedPaths = emptySet(),
                availableMicPaths = availableMicPaths,
                dictationControlHints = dictationHints,
                callExclusiveControls = callExclusive,
            )
        }

        val changes = mutableListOf<ControlChange>()
        val matchedPaths = linkedSetOf<String>()
        val skippedSharedPaths = linkedSetOf<String>()

        for ((pathName, pathEl) in pathMap) {
            val eligible = isDictationPath(pathName) || (includeGeneralMic && isGeneralMicPath(pathName))
            if (!eligible) continue

            if (protectSharedPaths && pathName in protectedSubpaths) {
                skippedSharedPaths += pathName
                continue
            }

            // 1. Patch direct <ctl> gain controls on this path.
            val directGainNames = mutableSetOf<String>()
            for (ctlEl in directControlElements(pathEl)) {
                val ctlName = ctlEl.getAttribute("name")
                val oldVal = ctlEl.getAttribute("value").toIntOrNull() ?: continue
                if (!isGainControl(ctlName)) continue
                directGainNames += ctlName
                val newVal = computeBoostedValue(ctlName, oldVal, boostDb)
                if (newVal != oldVal) {
                    ctlEl.setAttribute("value", newVal.toString())
                    matchedPaths += pathName
                    changes += ControlChange(pathName, ctlName, oldVal, newVal, isolatedFromCall = false)
                }
            }

            // 2. If this dictation path inherits gain controls from a shared sub-path (e.g. main-mic)
            //    that is ALSO used by call paths, inject overrides directly into this dictation path
            //    so phone calls remain completely untouched.
            if (isDictationPath(pathName)) {
                val inheritedCtls = collectInheritedGainControls(pathName, pathMap)
                for ((ctlName, oldVal) in inheritedCtls) {
                    if (ctlName in directGainNames) continue
                    val newVal = computeBoostedValue(ctlName, oldVal, boostDb)
                    if (newVal != oldVal) {
                        val overrideEl = doc.createElement("ctl")
                        overrideEl.setAttribute("name", ctlName)
                        overrideEl.setAttribute("value", newVal.toString())
                        pathEl.appendChild(overrideEl)
                        directGainNames += ctlName
                        matchedPaths += pathName
                        changes += ControlChange(pathName, ctlName, oldVal, newVal, isolatedFromCall = true)
                    }
                }
            }
        }

        val outXml = if (changes.isNotEmpty()) serializeDocument(doc, xml.trimStart().startsWith("<?xml")) else xml
        return XmlPatchOutcome(
            patchedXml = outXml,
            changes = changes,
            matchedPaths = matchedPaths,
            skippedSharedPaths = skippedSharedPaths,
            availableMicPaths = availableMicPaths,
            dictationControlHints = dictationHints,
            callExclusiveControls = callExclusive,
        )
    }

    fun extractHints(xmlContents: List<String>): Pair<Set<String>, Set<String>> {
        val dict = linkedSetOf<String>()
        val callOnly = linkedSetOf<String>()
        for (xml in xmlContents) {
            val outcome = patchXml(xml, boostDb = 0, includeGeneralMic = false, protectSharedPaths = true)
            dict += outcome.dictationControlHints
            callOnly += outcome.callExclusiveControls
        }
        return dict to (callOnly - dict)
    }

    private fun parseDocument(xml: String): Document? = runCatching {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            isValidating = false
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
    }.getOrNull()

    private fun serializeDocument(doc: Document, includeDeclaration: Boolean): String {
        val transformer = TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.INDENT, "yes")
            setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "4")
            setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, if (includeDeclaration) "no" else "yes")
        }
        val writer = StringWriter()
        transformer.transform(DOMSource(doc), StreamResult(writer))
        return writer.toString()
    }

    private fun collectTopLevelPaths(doc: Document): LinkedHashMap<String, Element> {
        val result = linkedMapOf<String, Element>()
        val root = doc.documentElement ?: return result
        val children = root.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.ELEMENT_NODE && node.nodeName == "path") {
                val el = node as Element
                val name = el.getAttribute("name")
                if (name.isNotBlank() && el.hasChildNodes()) {
                    result[name] = el
                }
            }
        }
        return result
    }

    private fun directControlElements(pathEl: Element): List<Element> {
        val out = mutableListOf<Element>()
        val children = pathEl.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.ELEMENT_NODE && node.nodeName == "ctl") {
                out += node as Element
            }
        }
        return out
    }

    private fun directSubpathRefs(pathEl: Element): List<String> {
        val out = mutableListOf<String>()
        val children = pathEl.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.ELEMENT_NODE && node.nodeName == "path") {
                val refName = (node as Element).getAttribute("name")
                if (refName.isNotBlank()) out += refName
            }
        }
        return out
    }

    private fun collectReachablePathNames(
        rootName: String,
        pathMap: Map<String, Element>,
        visited: MutableSet<String> = linkedSetOf(),
    ): Set<String> {
        val el = pathMap[rootName] ?: return visited
        for (ref in directSubpathRefs(el)) {
            if (visited.add(ref)) {
                collectReachablePathNames(ref, pathMap, visited)
            }
        }
        return visited
    }

    private fun collectInheritedGainControls(
        rootName: String,
        pathMap: Map<String, Element>,
    ): Map<String, Int> {
        val out = linkedMapOf<String, Int>()
        val subpaths = collectReachablePathNames(rootName, pathMap)
        for (subName in subpaths) {
            val el = pathMap[subName] ?: continue
            for (ctl in directControlElements(el)) {
                val ctlName = ctl.getAttribute("name")
                val value = ctl.getAttribute("value").toIntOrNull() ?: continue
                if (ctlName.isNotBlank() && isGainControl(ctlName) && !out.containsKey(ctlName)) {
                    out[ctlName] = value
                }
            }
        }
        return out
    }

    fun discoverMixerFiles(): List<String> {
        val cmd = "find /vendor/etc /odm/etc -maxdepth 5 -type f \\( -iname '*mixer_gains*.xml' -o -iname '*mixer_paths*.xml' \\) 2>/dev/null | sort -u"
        val res = RootShell.run(cmd)
        if (!res.ok || res.stdout.isBlank()) return emptyList()
        return res.stdout.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("/") && it.endsWith(".xml") }
            .toList()
    }

    fun getMountedMixerFiles(): List<String> {
        val res = RootShell.run("nsenter -t 1 -m -- mount 2>/dev/null | grep -E 'mixer_(gains|paths)' || mount | grep -E 'mixer_(gains|paths)'")
        if (res.stdout.isBlank()) return emptyList()
        return res.stdout.lineSequence()
            .mapNotNull { line ->
                val parts = line.split(" ")
                val onIdx = parts.indexOf("on")
                if (onIdx >= 0 && onIdx + 1 < parts.size) parts[onIdx + 1] else null
            }
            .distinct()
            .toList()
    }

    fun discoverRunningAudioHalServices(): List<String> {
        val res = RootShell.run("getprop | grep -E '\\[init\\.svc\\..*audio.*\\]: \\[running\\]'")
        if (!res.ok || res.stdout.isBlank()) return emptyList()
        return res.stdout.lineSequence()
            .mapNotNull { line ->
                val start = line.indexOf("[init.svc.")
                val end = line.indexOf("]", start.coerceAtLeast(0))
                if (start >= 0 && end > start + 10) line.substring(start + 10, end) else null
            }
            .distinct()
            .toList()
    }

    fun restartAudioStack(discoveredHalServices: List<String>) {
        val fallbackServices = listOf(
            "vendor.audio-hal",
            "vendor.audio-hal-aidl",
            "vendor.audio-hal-2-0",
            "audio-hal-2-0",
            "audio-hal-4-0-msd",
        )
        val allServices = (discoveredHalServices + fallbackServices).distinct()
        val script = buildString {
            for (svc in allServices) {
                append("if getprop \"init.svc.$svc\" 2>/dev/null | grep -q running; then ")
                append("stop \"$svc\" 2>/dev/null || true; start \"$svc\" 2>/dev/null || true; ")
                append("fi\n")
            }
            append("pkill -f 'android\\.hardware\\.audio' 2>/dev/null || true\n")
            append("killall audioserver 2>/dev/null || pkill audioserver 2>/dev/null || true\n")
        }
        RootShell.run(script)
    }
}
