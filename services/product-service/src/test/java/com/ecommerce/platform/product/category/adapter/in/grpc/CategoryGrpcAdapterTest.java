package com.ecommerce.platform.product.category.adapter.in.grpc;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.ecommerce.platform.product.category.application.CategoryService;
import com.ecommerce.platform.product.category.application.port.out.CategoryRepository;
import com.ecommerce.platform.product.category.domain.Category;
import com.ecommerce.platform.product.category.domain.CategoryDraft;
import com.google.protobuf.InvalidProtocolBufferException;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;
import product.CreateCategoryRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CategoryGrpcAdapterTest {

    @Test
    void generatedRequestParserRejectsMalformedUtf8() {
        // Field 1 (name), one byte, not a valid UTF-8 sequence.
        byte[] bytes = {0x0a, 0x01, (byte) 0xff};

        assertThatThrownBy(() -> CreateCategoryRequest.parseFrom(bytes))
            .isInstanceOf(InvalidProtocolBufferException.class);
    }

    @Test
    void unexpectedPersistenceFailureReturnsGenericInternalStatus() {
        var databaseFailure = new IllegalStateException("private storage detail");
        var repository = new CategoryRepository() {
            @Override
            public Category insert(CategoryDraft draft) {
                throw databaseFailure;
            }

            @Override
            public List<Category> findAllByIdAscending() {
                throw new AssertionError("Create must not list categories");
            }
        };
        var adapter = new CategoryGrpcAdapter(new CategoryService(repository));
        var response = new CompletableFuture<product.Category>();

        adapter.createCategory(CreateCategoryRequest.newBuilder().setName("Valid name").build(), new StreamObserver<>() {
            @Override
            public void onNext(product.Category category) {
                response.complete(category);
            }

            @Override
            public void onError(Throwable failure) {
                response.completeExceptionally(failure);
            }

            @Override
            public void onCompleted() {
                response.completeExceptionally(new AssertionError("Unexpected successful completion"));
            }
        });

        assertThatThrownBy(() -> response.get(5, TimeUnit.SECONDS)).cause()
            .isInstanceOfSatisfying(StatusRuntimeException.class, failure -> {
                assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.INTERNAL);
                assertThat(failure.getStatus().getDescription()).isEqualTo("Category request failed");
                assertThat(failure.getCause()).isSameAs(databaseFailure);
            });
    }
}
