package com.ecommerce.platform.product.category.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

interface CategoryJpaRepository extends JpaRepository<CategoryEntity, Long> {
}
