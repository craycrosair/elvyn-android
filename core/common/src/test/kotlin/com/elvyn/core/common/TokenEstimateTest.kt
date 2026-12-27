package com.elvyn.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** AUD-009: a prompt that was estimated too small did not fit the model, and the chat showed an empty reply. */
class TokenEstimateTest {
    /** Tokens counted with the Qwen3.5 vocabulary that ships with the pinned llama.cpp. */
    private val counted = listOf(
        "The quick brown fox jumps over the lazy dog and then writes a long letter to the bank about interest rates." to 22,
        "for (int i = 0; i < n; ++i) { if (a[i] != b[i]) return false; }\n\treturn std::make_pair(x, y);" to 38,
        "കേരളത്തിലെ മഴക്കാലം വളരെ മനോഹരമാണ്, പുഴകളും തോടുകളും നിറഞ്ഞൊഴുകുന്നു." to 97,
        "मुझे कल सुबह बाज़ार जाना है और वहाँ से सब्ज़ियाँ खरीदनी हैं।" to 58,
        "أريد أن أكتب رسالة طويلة إلى صديقي عن الرحلة التي قمنا بها." to 20,
        "我明天早上要去市场买一些新鲜的蔬菜和水果，然后回家做饭。" to 17,
        "내일 아침에 시장에 가서 신선한 야채와 과일을 살 예정입니다." to 26,
        "Завтра утром я пойду на рынок и куплю свежие овощи и фрукты." to 29,
        "4096 13,583,616 0x7fffe 2026-12-27 3.14159265" to 43,
    )

    @Test
    fun theEstimateIsNeverMuchBelowTheRealCount() {
        for ((text, real) in counted) {
            val estimate = TextSafety.estimateTokens(text)
            assertTrue("$real tokens estimated as $estimate: $text", estimate >= real * 0.9)
            assertTrue("$real tokens estimated as $estimate, which wastes the context: $text", estimate <= real * 3)
        }
    }

    @Test
    fun emptyTextCostsNothingAndAnythingElseCostsSomething() {
        assertEquals(0, TextSafety.estimateTokens(""))
        assertEquals(1, TextSafety.estimateTokens("a"))
    }
}
