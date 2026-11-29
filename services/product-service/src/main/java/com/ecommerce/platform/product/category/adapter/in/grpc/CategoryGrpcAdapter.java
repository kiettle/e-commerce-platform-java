package com.ecommerce.platform.product.category.adapter.in.grpc;

import java.util.Optional;

import com.ecommerce.platform.product.category.application.CategoryService;
import com.ecommerce.platform.product.category.application.CategorySlugAlreadyExistsException;
import com.ecommerce.platform.product.category.domain.InvalidCategoryException;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import product.Category;
import product.CreateCategoryRequest;
import product.ListCategoriesRequest;
import product.ListCategoriesResponse;
import product.ProductServiceGrpc;

@Service
class CategoryGrpcAdapter extends ProductServiceGrpc.ProductServiceImplBase {

    private static final Logger LOGGER = LoggerFactory.getLogger(CategoryGrpcAdapter.class);

    private final CategoryService categories;

    CategoryGrpcAdapter(CategoryService categories) {
        this.categories = categories;
    }

    @Override
    public void createCategory(CreateCategoryRequest request, StreamObserver<Category> observer) {
        var slug = request.hasSlug() ? Optional.of(request.getSlug()) : Optional.<String>empty();
        Category response;
        try {
            response = toResponse(categories.create(request.getName(), slug));
        } catch (InvalidCategoryException failure) {
            observer.onError(Status.INVALID_ARGUMENT.withDescription(failure.getMessage()).asRuntimeException());
            return;
        } catch (CategorySlugAlreadyExistsException failure) {
            observer.onError(Status.ALREADY_EXISTS.withDescription(failure.getMessage()).withCause(failure)
                .asRuntimeException());
            return;
        } catch (RuntimeException failure) {
            observer.onError(unexpectedFailure("CreateCategory", failure));
            return;
        }
        observer.onNext(response);
        observer.onCompleted();
    }

    @Override
    public void listCategories(ListCategoriesRequest request, StreamObserver<ListCategoriesResponse> observer) {
        ListCategoriesResponse response;
        try {
            var items = categories.list().stream().map(CategoryGrpcAdapter::toResponse).toList();
            response = ListCategoriesResponse.newBuilder().addAllCategories(items).build();
        } catch (RuntimeException failure) {
            observer.onError(unexpectedFailure("ListCategories", failure));
            return;
        }
        observer.onNext(response);
        observer.onCompleted();
    }

    private static Category toResponse(com.ecommerce.platform.product.category.domain.Category category) {
        return Category.newBuilder().setId(category.id()).setName(category.name()).setSlug(category.slug()).build();
    }

    private static StatusRuntimeException unexpectedFailure(String operation, RuntimeException failure) {
        LOGGER.atError().addKeyValue("operation", operation).addKeyValue("exceptionType", failure.getClass().getName())
            .log("Category RPC failed");
        return Status.INTERNAL.withDescription("Category request failed").withCause(failure).asRuntimeException();
    }
}
