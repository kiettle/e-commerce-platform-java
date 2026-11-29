package com.ecommerce.platform.product.category.application;

public class CategorySlugAlreadyExistsException extends RuntimeException {

    public CategorySlugAlreadyExistsException(Throwable cause) {
        super("Category slug already exists", cause);
    }
}
