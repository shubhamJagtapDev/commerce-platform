package com.commerce.catalog.domain;

import java.util.ArrayList;
import java.util.List;

/** What a draft needs before it can become public. Images and a long description stay optional. */
public final class PublishPolicy {
    private PublishPolicy() {}

    /** Returns every missing part of the draft. An empty list means the draft can be published. */
    public static List<Violation> missingParts(Draft draft) {
        List<Violation> missing = new ArrayList<>();
        if (draft.name() == null) {
            missing.add(new Violation("name", ViolationCode.REQUIRED));
        }
        if (draft.shortDescription() == null) {
            missing.add(new Violation("shortDescription", ViolationCode.REQUIRED));
        }
        if (draft.brandId() == null) {
            missing.add(new Violation("brandId", ViolationCode.REQUIRED));
        }
        boolean sellable = false;
        for (int index = 0; index < draft.variants().size(); index++) {
            Draft.Variant variant = draft.variants().get(index);
            sellable |= variant.sellable();
            if (variant.sellable() && variant.price() == null) {
                missing.add(new Violation("variants[" + index + "].price.amount", ViolationCode.REQUIRED));
            }
        }
        if (!sellable) {
            missing.add(new Violation("variants", ViolationCode.REQUIRED));
        }
        return missing;
    }
}
