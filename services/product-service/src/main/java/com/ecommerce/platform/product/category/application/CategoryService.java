package com.ecommerce.platform.product.category.application;

import java.util.List;
import java.util.Optional;

import com.ecommerce.platform.product.category.application.port.out.CategoryRepository;
import com.ecommerce.platform.product.category.domain.Category;
import com.ecommerce.platform.product.category.domain.CategoryDraft;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CategoryService {

    private final CategoryRepository categories;

    public CategoryService(CategoryRepository categories) {
        this.categories = categories;
    }

    @Transactional
    public Category create(String name, Optional<String> slug) {
        return categories.insert(CategoryDraft.from(name, slug));
    }

    @Transactional(readOnly = true)
    public List<Category> list() {
        return categories.findAllByIdAscending();
    }
}
