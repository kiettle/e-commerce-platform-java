package com.ecommerce.platform.product.category.adapter.out.persistence;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;

import com.ecommerce.platform.product.category.application.CategorySlugAlreadyExistsException;
import com.ecommerce.platform.product.category.application.port.out.CategoryRepository;
import com.ecommerce.platform.product.category.domain.Category;
import com.ecommerce.platform.product.category.domain.CategoryDraft;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Repository;

@Repository
class CategoryPersistenceAdapter implements CategoryRepository {

    private static final String SLUG_UNIQUE_CONSTRAINT = "categories_slug_key";

    private final CategoryJpaRepository categories;
    private final Clock clock;

    CategoryPersistenceAdapter(CategoryJpaRepository categories, Clock clock) {
        this.categories = categories;
        this.clock = clock;
    }

    @Override
    public Category insert(CategoryDraft draft) {
        var now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        try {
            return categories.saveAndFlush(new CategoryEntity(draft, now)).toDomain();
        } catch (DataIntegrityViolationException failure) {
            if (failure.getMostSpecificCause() instanceof PSQLException databaseFailure
                && PSQLState.UNIQUE_VIOLATION.getState().equals(databaseFailure.getSQLState())
                && databaseFailure.getServerErrorMessage() != null
                && SLUG_UNIQUE_CONSTRAINT.equals(databaseFailure.getServerErrorMessage().getConstraint())) {
                throw new CategorySlugAlreadyExistsException(failure);
            }
            throw failure;
        }
    }

    @Override
    public List<Category> findAllByIdAscending() {
        return categories.findAll(Sort.by("id")).stream().map(CategoryEntity::toDomain).toList();
    }
}
