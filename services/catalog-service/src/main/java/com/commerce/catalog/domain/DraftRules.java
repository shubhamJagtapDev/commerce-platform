package com.commerce.catalog.domain;

import com.commerce.catalog.problem.DraftInvalidException;
import com.commerce.catalog.problem.Violation;
import com.commerce.catalog.problem.ViolationCode;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/** The rules for a saved draft. A draft can be incomplete, but every supplied value must be valid. */
public final class DraftRules {
    private static final int MAX_NAME = 200;
    private static final int MAX_SHORT_DESCRIPTION = 2_000;
    private static final int MAX_IMAGES = 10;
    private static final int MAX_IMAGE_URL = 2_048;
    private static final int MAX_OPTIONS = 2;
    private static final int MAX_OPTION_TEXT = 50;
    private static final int MAX_VARIANTS = 100;

    private final Predicate<UUID> brandExists;
    private final Predicate<UUID> categoryExists;

    public DraftRules(Predicate<UUID> brandExists, Predicate<UUID> categoryExists) {
        this.brandExists = brandExists;
        this.categoryExists = categoryExists;
    }

    /**
     * Returns the normalized draft.
     *
     * @throws DraftInvalidException with every violation, when a value breaks a rule
     */
    public Draft check(DraftProposal proposal) {
        Check check = new Check();
        String name = check.optionalText("name", proposal.name(), MAX_NAME);
        String shortDescription =
                check.optionalText("shortDescription", proposal.shortDescription(), MAX_SHORT_DESCRIPTION);
        UUID brandId = proposal.brandId() == null ? null : check.reference("brandId", proposal.brandId(), brandExists);
        UUID categoryId = check.reference("categoryId", proposal.categoryId(), categoryExists);
        List<String> imageUrls = check.imageUrls(proposal.imageUrls());
        String longDescription = check.longDescription(proposal.longDescription());
        List<String> optionNames = check.optionNames(proposal.optionNames());
        List<Draft.Variant> variants =
                check.variants(proposal.variants(), proposal.optionNames().size());

        if (categoryId == null || !check.violations.isEmpty()) {
            throw new DraftInvalidException(check.violations);
        }
        return new Draft(
                name, shortDescription, brandId, categoryId, imageUrls, longDescription, optionNames, variants);
    }

    /** One check of one proposal. A method that returns null or skips an element has recorded the violation. */
    private static final class Check {
        private final List<Violation> violations = new ArrayList<>();

        private void reject(String field, ViolationCode code) {
            violations.add(new Violation(field, code));
        }

        private @Nullable String optionalText(String field, @Nullable String value, int maxLength) {
            return value == null ? null : text(field, value, maxLength);
        }

        private @Nullable String text(String field, @Nullable String value, int maxLength) {
            if (value == null) {
                reject(field, ViolationCode.REQUIRED);
                return null;
            }
            if (!StorableText.isStorable(value)) {
                reject(field, ViolationCode.INVALID);
                return null;
            }
            String normalized = StorableText.normalize(value);
            if (normalized.isEmpty()) {
                reject(field, ViolationCode.BLANK);
                return null;
            }
            if (normalized.codePointCount(0, normalized.length()) > maxLength) {
                reject(field, ViolationCode.TOO_LONG);
                return null;
            }
            return normalized;
        }

        private @Nullable UUID id(String field, @Nullable String value) {
            if (value == null) {
                reject(field, ViolationCode.REQUIRED);
                return null;
            }
            UUID id = UuidText.parse(value).orElse(null);
            if (id == null) {
                reject(field, ViolationCode.INVALID);
            }
            return id;
        }

        private @Nullable UUID reference(String field, @Nullable String value, Predicate<UUID> exists) {
            UUID id = id(field, value);
            if (id != null && !exists.test(id)) {
                reject(field, ViolationCode.UNKNOWN);
                return null;
            }
            return id;
        }

        private List<String> imageUrls(List<@Nullable String> values) {
            if (values.size() > MAX_IMAGES) {
                reject("imageUrls", ViolationCode.TOO_MANY);
                return List.of();
            }
            Set<String> seen = new HashSet<>();
            List<String> urls = new ArrayList<>();
            for (int index = 0; index < values.size(); index++) {
                String field = "imageUrls[" + index + "]";
                String url = text(field, values.get(index), MAX_IMAGE_URL);
                if (url == null) {
                    continue;
                }
                if (!isSafeHttpsUrl(url)) {
                    reject(field, ViolationCode.INVALID);
                } else if (!seen.add(url)) {
                    reject(field, ViolationCode.DUPLICATE);
                } else {
                    urls.add(url);
                }
            }
            return urls;
        }

        private static boolean isSafeHttpsUrl(String url) {
            try {
                URI uri = new URI(url);
                return "https".equalsIgnoreCase(uri.getScheme())
                        && uri.getHost() != null
                        && uri.getRawUserInfo() == null
                        && uri.getRawFragment() == null;
            } catch (URISyntaxException exception) {
                return false;
            }
        }

        private @Nullable String longDescription(@Nullable Object value) {
            if (value == null) {
                return null;
            }
            if (!(value instanceof Map<?, ?> object)) {
                reject("longDescription", ViolationCode.INVALID);
                return null;
            }
            LongDescriptionText stored = new LongDescriptionText(object);
            ViolationCode problem = stored.problem();
            if (problem != null) {
                reject("longDescription", problem);
                return null;
            }
            return stored.text();
        }

        private List<String> optionNames(List<@Nullable String> values) {
            if (values.size() > MAX_OPTIONS) {
                reject("optionNames", ViolationCode.TOO_MANY);
                return List.of();
            }
            List<String> names = new ArrayList<>();
            for (int index = 0; index < values.size(); index++) {
                String field = "optionNames[" + index + "]";
                String name = text(field, values.get(index), MAX_OPTION_TEXT);
                if (name == null) {
                    continue;
                }
                if (names.contains(name)) {
                    reject(field, ViolationCode.DUPLICATE);
                } else {
                    names.add(name);
                }
            }
            return names;
        }

        private List<Draft.Variant> variants(List<DraftProposal.@Nullable Variant> values, int optionCount) {
            if (values.isEmpty()) {
                reject("variants", ViolationCode.REQUIRED);
                return List.of();
            }
            if (values.size() > MAX_VARIANTS) {
                reject("variants", ViolationCode.TOO_MANY);
                return List.of();
            }
            Set<UUID> seenIds = new HashSet<>();
            Set<List<String>> seenOptions = new HashSet<>();
            List<Draft.Variant> variants = new ArrayList<>();
            for (int index = 0; index < values.size(); index++) {
                String field = "variants[" + index + "]";
                DraftProposal.Variant value = values.get(index);
                if (value == null) {
                    reject(field, ViolationCode.REQUIRED);
                    continue;
                }
                UUID variantId = id(field + ".variantId", value.variantId());
                if (variantId != null && !seenIds.add(variantId)) {
                    reject(field + ".variantId", ViolationCode.DUPLICATE);
                }
                List<String> optionValues = optionValues(field + ".optionValues", value.optionValues(), optionCount);
                if (optionValues != null && !seenOptions.add(optionValues)) {
                    reject(field + ".optionValues", ViolationCode.DUPLICATE);
                }
                if (value.sellable() == null) {
                    reject(field + ".sellable", ViolationCode.REQUIRED);
                }
                Money price = value.price() == null ? null : price(field + ".price", value.price());
                if (variantId != null && optionValues != null && value.sellable() != null) {
                    variants.add(new Draft.Variant(variantId, optionValues, value.sellable(), price));
                }
            }
            return variants;
        }

        private @Nullable List<String> optionValues(String field, List<@Nullable String> values, int optionCount) {
            if (values.size() != optionCount) {
                reject(field, ViolationCode.COUNT_MISMATCH);
                return null;
            }
            if (optionCount > MAX_OPTIONS) {
                // Already rejected as too many option names.
                return null;
            }
            List<String> texts = new ArrayList<>();
            for (int index = 0; index < values.size(); index++) {
                String text = text(field + "[" + index + "]", values.get(index), MAX_OPTION_TEXT);
                if (text != null) {
                    texts.add(text);
                }
            }
            return texts.size() == optionCount ? texts : null;
        }

        private @Nullable Money price(String field, DraftProposal.Price value) {
            if (value.currency() == null) {
                reject(field + ".currency", ViolationCode.REQUIRED);
            } else if (!Money.CURRENCY.equals(value.currency())) {
                reject(field + ".currency", ViolationCode.INVALID);
            }
            if (value.amount() == null) {
                reject(field + ".amount", ViolationCode.REQUIRED);
                return null;
            }
            Money price = Money.parseInr(value.amount()).orElse(null);
            if (price == null) {
                reject(field + ".amount", ViolationCode.INVALID);
            }
            return price;
        }
    }
}
