package axiom

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import kotlinx.serialization.json.*

/**
 * Coaching in plain words. The engine works out every number; Claude only puts them into sentences, and its text is used only if every
 * number in it appears in the facts it was given. Without an API key (ANTHROPIC_API_KEY), or if the check fails, the same facts are written
 * out by fixed rules.
 */
class Coach(
    private val client: AnthropicClient? =
        runCatching { if (System.getenv("ANTHROPIC_API_KEY").isNullOrBlank()) null else AnthropicOkHttpClient.fromEnv() }.getOrNull()
) {
    /** The facts for one rider's session, one per line, as the engine gave them. */
    fun facts(name: String, laps: JsonArray, tips: JsonArray, ideal: JsonObject? = null): List<String> {
        val times = laps.mapNotNull { it.jsonObject["time"]?.jsonPrimitive?.doubleOrNull }
        if (times.isEmpty()) return emptyList()
        val best = times.min()
        val bestLap = times.indexOf(best) + 1
        return buildList {
            add("Rider: $name")
            add("Laps: ${times.size}")
            add("Best lap: lap $bestLap, %.2f s".format(best))
            add("Average lap: %.2f s".format(times.average()))
            add("Slowest lap: %.2f s".format(times.max()))
            tips
                .sortedByDescending { it.jsonObject["loss"]?.jsonPrimitive?.doubleOrNull ?: 0.0 }
                .take(3)
                .forEach { t ->
                    val o = t.jsonObject
                    add(
                        "Turn ${o["corner"]}: %.2f s lost on lap ${o["lap"]}; ${o["reasons"]?.jsonArray?.joinToString(", ") { it.jsonPrimitive.content }} than the best lap"
                            .format(o["loss"]!!.jsonPrimitive.double)
                    )
                }
            ideal?.let { i ->
                val gain = i["gain"]?.jsonPrimitive?.doubleOrNull ?: return@let
                val target = i["ideal_time"]?.jsonPrimitive?.doubleOrNull ?: return@let
                if (gain < 0.05) return@let
                add("Ideal line: about %.1f s a lap, a %.1f s lap is possible".format(gain, target))
                (i["corners"] as? JsonArray).orEmpty().take(2).forEach { c ->
                    val o = c.jsonObject
                    add("Line at turn ${o["corner"]}: %.2f s".format(o["gain"]!!.jsonPrimitive.double))
                }
            }
        }
    }

    /** Fixed-rule version: always available, and the fallback. */
    fun rules(facts: List<String>): String {
        if (facts.isEmpty()) return "No complete laps yet."
        val best = facts.first { it.startsWith("Best lap") }.removePrefix("Best lap: ")
        val turns = facts.filter { it.startsWith("Turn ") }
        val line = facts.firstOrNull { it.startsWith("Ideal line: ") }?.removePrefix("Ideal line: ")
        val lineTurns = facts.filter { it.startsWith("Line at turn ") }.map { it.removePrefix("Line at ").substringBefore(":") }
        return "Your best was $best." +
            if (turns.isEmpty()) " Every corner was within what your phone can measure of your best lap."
            else
                " The most time went at " + turns.joinToString("; ") { it.substringBefore(";") } + ". Compare those corners in the replay." +
                    (line?.let { " A better line is worth $it" + (if (lineTurns.isEmpty()) "." else ", most of it at ${lineTurns.joinToString(" and ")}.") } ?: "")
    }

    /** Claude's wording, if available and every number checks out; otherwise the rules. Returns (text, source). */
    fun words(facts: List<String>): Pair<String, String> {
        val claude = client
        if (facts.isEmpty() || claude == null) return rules(facts) to "rules"
        val text =
            runCatching {
                    val params =
                        MessageCreateParams.builder()
                            .model("claude-opus-5-5")
                            .maxTokens(1024L)
                            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
                            .system(
                                "You are a calm, encouraging karting coach. Write 3 or 4 short sentences to the driver, in second person. Use only the facts given and copy every number exactly as written; do not add numbers, units or advice that the facts don't support. No lists, no headings."
                            )
                            .addUserMessage(facts.joinToString("\n"))
                            // a declined request is re-run on Anthropic's recommended model instead of failing
                            .putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
                            .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
                            .build()
                    val r = claude.messages().create(params)
                    if (r.stopReason().map { it.toString() }.orElse("") == "refusal") null
                    else
                        r.content()
                            .mapNotNull { b -> b.text().map { it.text() }.orElse(null) }
                            .joinToString("")
                            .trim()
                            .takeIf { it.isNotEmpty() }
                }
                .onFailure { System.err.println("coach: ${it.message}") }
                .getOrNull()
        return if (text != null && checked(text, facts)) text to "claude" else rules(facts) to "rules"
    }

    companion object {
        private val NUMBER = Regex("\\d+(?:\\.\\d+)?")

        /** Every number in [text] must be one of the facts' numbers: nothing invented, nothing rounded differently. */
        fun checked(text: String, facts: List<String>): Boolean {
            val known = facts.flatMap { NUMBER.findAll(it).map { m -> m.value }.toList() }.toSet()
            return NUMBER.findAll(text).all { it.value in known }
        }
    }
}
