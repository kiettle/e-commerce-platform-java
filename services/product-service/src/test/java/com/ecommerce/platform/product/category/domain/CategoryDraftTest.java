package com.ecommerce.platform.product.category.domain;

import java.util.Locale;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CategoryDraftTest {

    @Test
    void derivesSlugAndPreservesTheName() {
        var draft = CategoryDraft.from("  Home\t Office  ", Optional.empty());

        assertThat(draft.name()).isEqualTo("  Home\t Office  ");
        assertThat(draft.slug()).isEqualTo("home-office");
    }

    @Test
    void usesExplicitSlugAndCollapsesJavaWhitespace() {
        var draft = CategoryDraft.from("Café", Optional.of("\u2003Coffee\t\u2003 Shop\u2003"));

        assertThat(draft.name()).isEqualTo("Café");
        assertThat(draft.slug()).isEqualTo("coffee-shop");
    }

    @Test
    @ResourceLock(Resources.LOCALE)
    void lowercasesIndependentlyOfTheDefaultLocale() {
        var previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertThat(CategoryDraft.from("I", Optional.empty()).slug()).isEqualTo("i");
        } finally {
            Locale.setDefault(previous);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " \t\u2003"})
    void rejectsBlankNames(String name) {
        assertThatThrownBy(() -> CategoryDraft.from(name, Optional.of("valid")))
            .isInstanceOf(InvalidCategoryException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " \t\u2003", "a_b", "a/b", "-a", "a-", "a--b", "café"})
    void rejectsInvalidExplicitSlugs(String slug) {
        assertThatThrownBy(() -> CategoryDraft.from("Valid name", Optional.of(slug)))
            .isInstanceOf(InvalidCategoryException.class);
    }

    @Test
    void rejectsInvalidDerivedSlug() {
        assertThatThrownBy(() -> CategoryDraft.from("Café", Optional.empty()))
            .isInstanceOf(InvalidCategoryException.class);
    }

    @Test
    void checksNameLengthInCodePointsIncludingTrailingSpace() {
        var limit = "😀".repeat(255);

        assertThat(CategoryDraft.from(limit, Optional.of("valid")).name()).isEqualTo(limit);
        assertThatThrownBy(() -> CategoryDraft.from(limit + "😀", Optional.of("valid")))
            .isInstanceOf(InvalidCategoryException.class);
        assertThatThrownBy(() -> CategoryDraft.from(limit + " ", Optional.of("valid")))
            .isInstanceOf(InvalidCategoryException.class);
    }

    @Test
    void checksSlugLengthAfterNormalization() {
        var limit = "a".repeat(255);

        assertThat(CategoryDraft.from("Name", Optional.of(" " + limit + " ")).slug()).isEqualTo(limit);
        assertThatThrownBy(() -> CategoryDraft.from("Name", Optional.of(limit + "a")))
            .isInstanceOf(InvalidCategoryException.class);
    }

    @ParameterizedTest
    @MethodSource("invalidText")
    void rejectsNulAndUnpairedSurrogatesInBothFields(String text) {
        assertThatThrownBy(() -> CategoryDraft.from(text, Optional.of("valid")))
            .isInstanceOf(InvalidCategoryException.class);
        assertThatThrownBy(() -> CategoryDraft.from("Name", Optional.of(text)))
            .isInstanceOf(InvalidCategoryException.class);
    }

    static String[] invalidText() {
        return new String[] {"a\0b", "a\uD800b", "a\uDC00b"};
    }
}
