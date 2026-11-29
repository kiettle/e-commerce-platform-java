package com.ecommerce.platform.product.category.application.port.out;

import java.util.List;

import com.ecommerce.platform.product.category.domain.Category;
import com.ecommerce.platform.product.category.domain.CategoryDraft;

public interface CategoryRepository {

    Category insert(CategoryDraft draft);

    List<Category> findAllByIdAscending();
}
