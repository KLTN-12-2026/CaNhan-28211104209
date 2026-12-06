package com.carrental.modules.ai.parser;

import com.carrental.modules.ai.AiRequestDeadline;
import java.util.List;

/** Extraction is untrusted until a caller resolves catalog names and validates the full criteria. */
public interface CriteriaParser {
    record Extraction(String intent, String pickupDate, String returnDate, String pickupBranchName,
                      String returnBranchName, Integer passengers, Long budgetVndTotal,
                      String transmission, List<String> unresolvedFields, List<String> conflicts) {}
    Extraction parse(String redactedText);
    default Extraction parse(String redactedText, AiRequestDeadline deadline) {
        deadline.requireRemaining();
        return parse(redactedText);
    }
    /** With the catalog's branch names the answer is a RENTAL/CONFLICT/OUT_OF_SCOPE decision (both adapters). */
    default Extraction parse(String redactedText, AiRequestDeadline deadline, List<String> branchNames) {
        return parse(redactedText, deadline);
    }
}
