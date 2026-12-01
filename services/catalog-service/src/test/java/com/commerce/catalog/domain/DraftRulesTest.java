package com.commerce.catalog.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DraftRulesTest {
    private static final UUID BRAND = UUID.randomUUID();
    private static final UUID CATEGORY = UUID.randomUUID();

    private final DraftRules rules = new DraftRules(BRAND::equals, CATEGORY::equals);

    @Test
    void onlyCategoryAndOneVariantAreNeededToSaveADraft() {
        Draft draft = saved(new Proposal());

        assertThat(draft.name()).isNull();
        assertThat(draft.shortDescription()).isNull();
        assertThat(draft.brandId()).isNull();
        assertThat(draft.categoryId()).isEqualTo(CATEGORY);
        assertThat(draft.imageUrls()).isEmpty();
        assertThat(draft.longDescription()).isNull();
        assertThat(draft.optionNames()).isEmpty();
        assertThat(draft.variants()).singleElement().satisfies(variant -> {
            assertThat(variant.optionValues()).isEmpty();
            assertThat(variant.price()).isNull();
        });
    }

    @Test
    void textIsTrimmedAndComposed() {
        Proposal proposal = new Proposal();
        proposal.name = "  Café Runner\n";
        proposal.optionNames = List.of(" Size ");
        proposal.variants = List.of(variant(List.of(" M ")));

        Draft draft = saved(proposal);

        assertThat(draft.name()).isEqualTo("Café Runner");
        assertThat(draft.optionNames()).containsExactly("Size");
        assertThat(draft.variants().getFirst().optionValues()).containsExactly("M");
    }

    @Test
    void lengthLimitsCountCharactersNotUtf16Units() {
        Proposal proposal = new Proposal();
        proposal.name = "👟".repeat(200);
        proposal.shortDescription = "x".repeat(2000);
        assertThat(saved(proposal).name()).hasSize(400);

        proposal.name = "👟".repeat(201);
        proposal.shortDescription = "x".repeat(2001);
        assertThat(violations(proposal))
                .containsExactlyInAnyOrder(
                        new Violation("name", ViolationCode.TOO_LONG),
                        new Violation("shortDescription", ViolationCode.TOO_LONG));
    }

    @Test
    void blankTextIsRejected() {
        Proposal proposal = new Proposal();
        proposal.name = "  ";
        proposal.shortDescription = "";

        assertThat(violations(proposal))
                .containsExactlyInAnyOrder(
                        new Violation("name", ViolationCode.BLANK),
                        new Violation("shortDescription", ViolationCode.BLANK));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a\u0000b", "a\uD83D", "\uDC5Fb"})
    void textThatPostgresCannotStoreIsRejected(String text) {
        Proposal proposal = new Proposal();
        proposal.name = text;
        proposal.longDescription = Map.of("key", text);

        assertThat(violations(proposal))
                .containsExactlyInAnyOrder(
                        new Violation("name", ViolationCode.INVALID),
                        new Violation("longDescription", ViolationCode.INVALID));
    }

    @Test
    void missingCategoryIsRejected() {
        Proposal proposal = new Proposal();
        proposal.categoryId = null;

        assertThat(violations(proposal)).containsExactly(new Violation("categoryId", ViolationCode.REQUIRED));
    }

    @Test
    void unknownBrandAndCategoryAreReportedTogether() {
        Proposal proposal = new Proposal();
        proposal.brandId = UUID.randomUUID().toString();
        proposal.categoryId = UUID.randomUUID().toString();

        assertThat(violations(proposal))
                .containsExactlyInAnyOrder(
                        new Violation("brandId", ViolationCode.UNKNOWN),
                        new Violation("categoryId", ViolationCode.UNKNOWN));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "abc", "1-1-1-1-1", "197f6853-810b-49a5-ad42-bd2379e7297e "})
    void malformedIdIsRejected(String id) {
        Proposal proposal = new Proposal();
        proposal.brandId = id;

        assertThat(violations(proposal)).containsExactly(new Violation("brandId", ViolationCode.INVALID));
    }

    @Test
    void tenUniqueHttpsImagesAreAccepted() {
        Proposal proposal = new Proposal();
        proposal.imageUrls = images(10);

        assertThat(saved(proposal).imageUrls()).hasSize(10).startsWith("https://img.example/0.png");
    }

    @Test
    void elevenImagesAreRejected() {
        Proposal proposal = new Proposal();
        proposal.imageUrls = images(11);

        assertThat(violations(proposal)).containsExactly(new Violation("imageUrls", ViolationCode.TOO_MANY));
    }

    @Test
    void repeatedImageIsRejected() {
        Proposal proposal = new Proposal();
        proposal.imageUrls = List.of("https://img.example/a.png", " https://img.example/a.png");

        assertThat(violations(proposal)).containsExactly(new Violation("imageUrls[1]", ViolationCode.DUPLICATE));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://img.example/a.png",
                "ftp://img.example/a.png",
                "//img.example/a.png",
                "a.png",
                "https:///a.png",
                "https:img.example",
                "https://user:secret@img.example/a.png",
                "https://@img.example/a.png",
                "https://img.example/a.png#top",
                "https://img.example/a.png#",
                "https://img.example/a b.png",
                "javascript:alert(1)"
            })
    void unsafeImageUrlIsRejected(String url) {
        Proposal proposal = new Proposal();
        proposal.imageUrls = List.of(url);

        assertThat(violations(proposal)).containsExactly(new Violation("imageUrls[0]", ViolationCode.INVALID));
    }

    @Test
    void imageUrlLengthIsLimited() {
        String prefix = "https://img.example/";
        Proposal proposal = new Proposal();
        proposal.imageUrls = List.of(prefix + "a".repeat(2048 - prefix.length()));
        assertThat(saved(proposal).imageUrls()).hasSize(1);

        proposal.imageUrls = List.of(prefix + "a".repeat(2049 - prefix.length()));
        assertThat(violations(proposal)).containsExactly(new Violation("imageUrls[0]", ViolationCode.TOO_LONG));
    }

    @Test
    void missingListElementIsRejected() {
        Proposal proposal = new Proposal();
        proposal.imageUrls = Collections.singletonList(null);
        proposal.optionNames = Collections.singletonList(null);
        proposal.variants = List.of(variant(Collections.singletonList(null)));

        assertThat(violations(proposal))
                .containsExactlyInAnyOrder(
                        new Violation("imageUrls[0]", ViolationCode.REQUIRED),
                        new Violation("optionNames[0]", ViolationCode.REQUIRED),
                        new Violation("variants[0].optionValues[0]", ViolationCode.REQUIRED));
    }

    @Test
    void threeOptionNamesAreRejected() {
        Proposal proposal = new Proposal();
        proposal.optionNames = List.of("Size", "Colour", "Fit");
        proposal.variants = List.of(variant(List.of("M", "Red", "Slim")));

        assertThat(violations(proposal)).containsExactly(new Violation("optionNames", ViolationCode.TOO_MANY));
    }

    @Test
    void equalOptionNamesAreRejected() {
        Proposal proposal = new Proposal();
        proposal.optionNames = List.of("Size", "Size ");
        proposal.variants = List.of(variant(List.of("M", "L")));

        assertThat(violations(proposal)).containsExactly(new Violation("optionNames[1]", ViolationCode.DUPLICATE));
    }

    @Test
    void optionTextIsLimitedAndNotBlank() {
        Proposal proposal = new Proposal();
        proposal.optionNames = List.of("x".repeat(51), " ");
        proposal.variants = List.of(variant(List.of("x".repeat(51), "")));

        assertThat(violations(proposal))
                .containsExactlyInAnyOrder(
                        new Violation("optionNames[0]", ViolationCode.TOO_LONG),
                        new Violation("optionNames[1]", ViolationCode.BLANK),
                        new Violation("variants[0].optionValues[0]", ViolationCode.TOO_LONG),
                        new Violation("variants[0].optionValues[1]", ViolationCode.BLANK));
    }

    @Test
    void eachVariantNeedsOneValueForEachOptionName() {
        Proposal proposal = new Proposal();
        proposal.optionNames = List.of("Size");
        proposal.variants = List.of(variant(List.of()), variant(List.of("M", "Red")), variant(List.of("L")));

        assertThat(violations(proposal))
                .containsExactlyInAnyOrder(
                        new Violation("variants[0].optionValues", ViolationCode.COUNT_MISMATCH),
                        new Violation("variants[1].optionValues", ViolationCode.COUNT_MISMATCH));
    }

    @Test
    void equalOptionCombinationsAreRejected() {
        Proposal proposal = new Proposal();
        proposal.optionNames = List.of("Size");
        proposal.variants = List.of(variant(List.of("M")), variant(List.of("m")), variant(List.of(" M")));

        assertThat(violations(proposal))
                .containsExactly(new Violation("variants[2].optionValues", ViolationCode.DUPLICATE));
    }

    @Test
    void productWithoutOptionsHasOneVariantOnly() {
        Proposal proposal = new Proposal();
        proposal.variants = List.of(variant(List.of()), variant(List.of()));

        assertThat(violations(proposal))
                .containsExactly(new Violation("variants[1].optionValues", ViolationCode.DUPLICATE));
    }

    @Test
    void variantCountIsLimited() {
        Proposal proposal = new Proposal();
        proposal.optionNames = List.of("Size");
        proposal.variants = sizes(100);
        assertThat(saved(proposal).variants()).hasSize(100);

        proposal.variants = sizes(101);
        assertThat(violations(proposal)).containsExactly(new Violation("variants", ViolationCode.TOO_MANY));

        proposal.variants = List.of();
        assertThat(violations(proposal)).containsExactly(new Violation("variants", ViolationCode.REQUIRED));
    }

    @Test
    void variantIdIsRequiredWellFormedAndUnique() {
        String id = UUID.randomUUID().toString();
        Proposal proposal = new Proposal();
        proposal.optionNames = List.of("Size");
        proposal.variants = List.of(
                new DraftProposal.Variant(id, List.of("S"), true, null),
                new DraftProposal.Variant(id.toUpperCase(Locale.ROOT), List.of("M"), true, null),
                new DraftProposal.Variant(null, List.of("L"), true, null),
                new DraftProposal.Variant("x", List.of("XL"), true, null));

        assertThat(violations(proposal))
                .containsExactlyInAnyOrder(
                        new Violation("variants[1].variantId", ViolationCode.DUPLICATE),
                        new Violation("variants[2].variantId", ViolationCode.REQUIRED),
                        new Violation("variants[3].variantId", ViolationCode.INVALID));
    }

    @Test
    void sellableIsRequiredAndAMissingVariantIsRejected() {
        Proposal proposal = new Proposal();
        proposal.optionNames = List.of("Size");
        proposal.variants =
                Arrays.asList(new DraftProposal.Variant(UUID.randomUUID().toString(), List.of("S"), null, null), null);

        assertThat(violations(proposal))
                .containsExactlyInAnyOrder(
                        new Violation("variants[0].sellable", ViolationCode.REQUIRED),
                        new Violation("variants[1]", ViolationCode.REQUIRED));
    }

    @Test
    void sellableVariantWithoutPriceIsAcceptedInADraft() {
        assertThat(saved(new Proposal()).variants().getFirst().sellable()).isTrue();
    }

    @Test
    void priceNeedsAValidAmountAndInr() {
        Proposal proposal = new Proposal();
        proposal.optionNames = List.of("Size");
        proposal.variants = List.of(
                priced("S", "800.005", "INR"),
                priced("M", "800.00", "USD"),
                priced("L", null, null),
                priced("XL", "800.00", "INR"));

        assertThat(violations(proposal))
                .containsExactlyInAnyOrder(
                        new Violation("variants[0].price.amount", ViolationCode.INVALID),
                        new Violation("variants[1].price.currency", ViolationCode.INVALID),
                        new Violation("variants[2].price.amount", ViolationCode.REQUIRED),
                        new Violation("variants[2].price.currency", ViolationCode.REQUIRED));
    }

    @Test
    void longDescriptionMustBeAnObject() {
        for (Object value : List.of("text", 5, true, List.of())) {
            Proposal proposal = new Proposal();
            proposal.longDescription = value;

            assertThat(violations(proposal)).containsExactly(new Violation("longDescription", ViolationCode.INVALID));
        }
    }

    @Test
    void longDescriptionKeepsExactNumbersAndNullValues() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("text", "quote \" slash \\ tab \t bell \u0007 é");
        value.put("numbers", List.of(new BigDecimal("1.50"), new BigDecimal("1E+3"), 7));
        value.put("flag", false);
        value.put("none", null);
        Proposal proposal = new Proposal();
        proposal.longDescription = value;

        Draft draft = saved(proposal);

        assertThat(draft.longDescription())
                .isEqualTo("{\"text\": \"quote \\\" slash \\\\ tab \\t bell \\u0007 é\", "
                        + "\"numbers\": [1.50, 1000, 7], \"flag\": false, \"none\": null}");
    }

    @Test
    void longDescriptionIsLimitedTo32KibAsStored() {
        // {"k": "..."} adds nine bytes around the value.
        Proposal proposal = new Proposal();
        proposal.longDescription = Map.of("k", "x".repeat(32768 - 9));
        assertThat(saved(proposal).longDescription()).hasSize(32768);

        proposal.longDescription = Map.of("k", "x".repeat(32768 - 8));
        assertThat(violations(proposal)).containsExactly(new Violation("longDescription", ViolationCode.TOO_LONG));

        proposal.longDescription = Map.of("k", "é".repeat(16380));
        assertThat(violations(proposal)).containsExactly(new Violation("longDescription", ViolationCode.TOO_LONG));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1E+999999999", "1E-999999999", "1E+40000", "1E-20000"})
    void numberThatIsTooLargeToStoreIsRejectedWithoutExpandingIt(String number) {
        Proposal proposal = new Proposal();
        proposal.longDescription = Map.of("n", new BigDecimal(number));

        assertThat(violations(proposal)).containsExactly(new Violation("longDescription", ViolationCode.TOO_LONG));
    }

    @Test
    @Timeout(5)
    void manyExpandingNumbersAreRejectedWithoutBuildingTheirText() {
        // Each number is 7 bytes in a request and 32,001 bytes as stored: 20,000 of them would need over 600 MB.
        Proposal proposal = new Proposal();
        proposal.longDescription = Map.of("n", Collections.nCopies(20_000, new BigDecimal("1E+32000")));
        long before = allocatedBytes();

        assertThat(violations(proposal)).containsExactly(new Violation("longDescription", ViolationCode.TOO_LONG));

        assertThat(allocatedBytes() - before).isLessThan(50_000_000);
    }

    private static long allocatedBytes() {
        return ((com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean()).getCurrentThreadAllocatedBytes();
    }

    private Draft saved(Proposal proposal) {
        DraftResult result = rules.check(proposal.build());
        assertThat(result).isInstanceOf(DraftResult.Valid.class);
        return ((DraftResult.Valid) result).draft();
    }

    private List<Violation> violations(Proposal proposal) {
        DraftResult result = rules.check(proposal.build());
        assertThat(result).isInstanceOf(DraftResult.Invalid.class);
        return ((DraftResult.Invalid) result).violations();
    }

    private static DraftProposal.Variant variant(List<@Nullable String> optionValues) {
        return new DraftProposal.Variant(UUID.randomUUID().toString(), optionValues, true, null);
    }

    private static DraftProposal.Variant priced(String size, @Nullable String amount, @Nullable String currency) {
        return new DraftProposal.Variant(
                UUID.randomUUID().toString(), List.of(size), true, new DraftProposal.Price(amount, currency));
    }

    private static List<DraftProposal.@Nullable Variant> sizes(int count) {
        List<DraftProposal.@Nullable Variant> sizes = new ArrayList<>();
        IntStream.range(0, count).forEach(size -> sizes.add(variant(List.of("S" + size))));
        return sizes;
    }

    private static List<@Nullable String> images(int count) {
        List<@Nullable String> images = new ArrayList<>();
        IntStream.range(0, count).forEach(image -> images.add("https://img.example/" + image + ".png"));
        return images;
    }

    /** The smallest draft that can be saved. A test changes only what it checks. */
    private static final class Proposal {
        private @Nullable String name;
        private @Nullable String shortDescription;
        private @Nullable String brandId;
        private @Nullable String categoryId = CATEGORY.toString();
        private List<@Nullable String> imageUrls = List.of();
        private @Nullable Object longDescription;
        private List<@Nullable String> optionNames = List.of();
        private List<DraftProposal.@Nullable Variant> variants = List.of(variant(List.of()));

        private DraftProposal build() {
            return new DraftProposal(
                    name, shortDescription, brandId, categoryId, imageUrls, longDescription, optionNames, variants);
        }
    }
}
