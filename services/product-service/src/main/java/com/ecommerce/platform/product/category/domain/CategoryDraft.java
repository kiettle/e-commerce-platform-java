package com.ecommerce.platform.product.category.domain;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

public record CategoryDraft(String name, String slug) {

    private static final int MAX_LENGTH = 255;
    private static final Pattern WHITESPACE = Pattern.compile("\\p{javaWhitespace}+");
    private static final Pattern SLUG_FORMAT = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");

    public CategoryDraft {
        if (name == null || name.isBlank() || name.codePointCount(0, name.length()) > MAX_LENGTH
            || name.codePoints().anyMatch(CategoryDraft::isInvalidCodePoint)) {
            throw new InvalidCategoryException("Category name must be nonblank, valid Unicode, and at most 255 characters");
        }
        if (slug == null) {
            throw new InvalidCategoryException("Category slug is required");
        }
        slug = WHITESPACE.matcher(slug.strip().toLowerCase(Locale.ROOT)).replaceAll("-");
        if (slug.length() > MAX_LENGTH || !SLUG_FORMAT.matcher(slug).matches()) {
            throw new InvalidCategoryException("Category slug must contain 1 to 255 letters or digits separated by single hyphens");
        }
    }

    public static CategoryDraft from(String name, Optional<String> slug) {
        return new CategoryDraft(name, slug.orElse(name));
    }

    private static boolean isInvalidCodePoint(int codePoint) {
        return codePoint == 0 || codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE;
    }
}
