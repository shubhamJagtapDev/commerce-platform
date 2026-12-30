package com.commerce.stripemock.refund;

import java.util.List;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/** The List object (api.md, section 2.7). */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
record RefundListReply(String object, List<RefundReply> data, boolean hasMore, String url) {

    static RefundListReply of(List<RefundReply> data, boolean hasMore) {
        return new RefundListReply("list", data, hasMore, "/v1/refunds");
    }
}
