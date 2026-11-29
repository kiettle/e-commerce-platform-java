package com.ecommerce.platform.product.category.adapter.out.persistence;

import java.time.Instant;

import com.ecommerce.platform.product.category.domain.Category;
import com.ecommerce.platform.product.category.domain.CategoryDraft;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "categories", schema = "public")
class CategoryEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String slug;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected CategoryEntity() {
    }

    CategoryEntity(CategoryDraft draft, Instant now) {
        name = draft.name();
        slug = draft.slug();
        createdAt = now;
        updatedAt = now;
    }

    Category toDomain() {
        return new Category(id, name, slug);
    }
}
