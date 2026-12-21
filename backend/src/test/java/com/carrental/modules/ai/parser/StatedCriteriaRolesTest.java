package com.carrental.modules.ai.parser;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** DEMO-H2 (chat-v8 V8-08 pattern, own wording): pickup and return branches stated in one settling sentence. */
class StatedCriteriaRolesTest {
    static final List<String> NAMES = List.of("KDrive Đà Nẵng", "KDrive Hà Nội");

    static Map<String, String> read(String text) { return StatedCriteria.from(text, NAMES); }

    @Test void aSettlingWordAndABareSecondBranchAreRead() {
        for (String text : List.of("Chốt nhận ở Hà Nội ngày 10/03/2027 rồi trả Đà Nẵng ngày 14/03/2027 nhé.",
                "Ok vậy nhận Hà Nội 10/03/2027 rồi trả Đà Nẵng 14/03/2027",
                "Mình chốt nhận xe tại KDrive Hà Nội và trả Đà Nẵng nha")) {
            var fields = read(text);
            assertEquals("KDrive Hà Nội", fields.get(StatedCriteria.PICKUP), text);
            assertEquals("KDrive Đà Nẵng", fields.get(StatedCriteria.RETURN), text);
        }
    }

    @Test void earlierWordingsStillRead() {
        var fields = read("Nhận xe ở Đà Nẵng rồi trả ở Hà Nội");
        assertEquals("KDrive Đà Nẵng", fields.get(StatedCriteria.PICKUP));
        assertEquals("KDrive Hà Nội", fields.get(StatedCriteria.RETURN));
        var one = read("Nhận xe ở Đà Nẵng ngày 10/03/2027");
        assertEquals("KDrive Đà Nẵng", one.get(StatedCriteria.PICKUP));
        assertFalse(one.containsKey(StatedCriteria.RETURN));
    }

    @Test void aChangeOfMindOrAnAlternativeBindsNothing() {
        assertTrue(read("Mình đổi ý, chốt lại nhận Hà Nội rồi trả Đà Nẵng").isEmpty(), "a change of mind is left to the model");
        var choice = read("Chốt nhận ở Hà Nội rồi trả Đà Nẵng hoặc Hà Nội");
        assertEquals("KDrive Hà Nội", choice.get(StatedCriteria.PICKUP));
        assertTrue(choice.containsKey(StatedCriteria.RETURN));
        assertNull(choice.get(StatedCriteria.RETURN), "an alternative return is asked, not guessed");
    }

    static Map<String, String> readCentral(String text) {
        return StatedCriteria.from(text, List.of("KDrive Đà Nẵng", "KDrive Hội An", "KDrive Huế"));
    }

    @Test void aWordOfIntentBeforeTheRolesIsRead() {
        // C-CHAT-TRIP-ENDS (website 15/12/2026): the model returned no branch and "tôi sẽ nhận" was not read.
        for (String text : List.of("tôi đang có kế hoạch thuê xe để đi du lịch , tôi sẽ nhận xe ở đà nẵng và trả xe ở hội an",
                "Mình dự định nhận xe tại Đà Nẵng rồi trả ở Hội An", "em muốn nhận ở đà nẵng và trả xe ở hội an nhé")) {
            var fields = readCentral(text);
            assertEquals("KDrive Đà Nẵng", fields.get(StatedCriteria.PICKUP), text);
            assertEquals("KDrive Hội An", fields.get(StatedCriteria.RETURN), text);
        }
        var reversed = readCentral("tôi sẽ trả xe ở hội an, còn nhận xe ở đà nẵng");
        assertEquals("KDrive Hội An", reversed.get(StatedCriteria.RETURN), "the return end said first stays the return");
        assertEquals("KDrive Đà Nẵng", reversed.get(StatedCriteria.PICKUP), "\"còn nhận\" after the comma is the pickup");
    }

    @Test void aSuppositionAnAlternativeOrOneVerbForTwoPlacesBindsNoEnd() {
        assertTrue(readCentral("nếu tôi nhận xe ở đà nẵng thì trả ở hội an được không").getOrDefault(StatedCriteria.PICKUP, null) == null,
            "a supposition is not a choice");
        for (String text : List.of("Nếu trời mưa, tôi sẽ nhận xe ở Đà Nẵng và trả xe ở Hội An.",
                "giả sử mình nhận xe ở đà nẵng, rồi trả xe ở hội an", "trường hợp kẹt lịch, em muốn nhận ở đà nẵng và trả ở hội an")) {
            var fields = readCentral(text);
            assertNull(fields.get(StatedCriteria.PICKUP), text);
            assertNull(fields.get(StatedCriteria.RETURN), text);
        }
        var alternative = readCentral("tôi sẽ nhận xe ở đà nẵng hoặc hội an");
        assertNull(alternative.get(StatedCriteria.PICKUP), "an alternative pickup is asked, not guessed");
        var oneVerb = readCentral("tôi sẽ nhận xe ở đà nẵng, hội an");
        assertNull(oneVerb.get(StatedCriteria.RETURN), "two places after one verb do not make a return");
        assertEquals(readCentral("nhận xe ở đà nẵng, hội an").get(StatedCriteria.PICKUP), oneVerb.get(StatedCriteria.PICKUP),
            "the word of intent reads the pickup exactly as the plain sentence does");
    }
}
