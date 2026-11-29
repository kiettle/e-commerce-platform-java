package com.ecommerce.platform.product.category.adapter.in.grpc;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.grpc.server.lifecycle.GrpcServerLifecycle;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import product.Category;
import product.CreateCategoryRequest;
import product.ListCategoriesRequest;
import product.ProductServiceGrpc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "spring.grpc.server.port=0")
@Testcontainers
class CategoryGrpcIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18");

    @DynamicPropertySource
    static void configureDataSource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    private GrpcServerLifecycle server;

    @Autowired
    private JdbcClient jdbc;

    private ManagedChannel channel;

    @BeforeEach
    void openChannelAndClearCategories() {
        jdbc.sql("delete from categories").update();
        channel = openChannel();
    }

    @AfterEach
    void closeChannel() throws InterruptedException {
        if (channel != null) {
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void createsCommittedCategoryWithDerivedSlugAndOriginalName() {
        var category = client(channel).createCategory(CreateCategoryRequest.newBuilder()
            .setName("  Home\t Office  ").build());

        assertThat(category.getId()).isPositive();
        assertThat(category.getName()).isEqualTo("  Home\t Office  ");
        assertThat(category.getSlug()).isEqualTo("home-office");
        assertThat(storedCategories()).containsExactly(category);
    }

    @Test
    void explicitSlugAllowsNameAtTheSupplementaryCodePointLimit() {
        var name = "😀".repeat(255);

        var category = client(channel).createCategory(CreateCategoryRequest.newBuilder()
            .setName(name).setSlug("  GIFT \t WRAP  ").build());

        assertThat(category.getName()).isEqualTo(name);
        assertThat(category.getSlug()).isEqualTo("gift-wrap");
        assertThat(storedCategories()).containsExactly(category);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " \t\u2003", "bad--slug", "bad\0slug"})
    void rejectsInvalidExplicitSlugWithoutWriting(String slug) {
        var request = CreateCategoryRequest.newBuilder().setName("Valid name").setSlug(slug).build();

        assertInvalid(request);
    }

    @Test
    void rejectsAnOmittedNameWithoutWriting() {
        assertInvalid(CreateCategoryRequest.newBuilder().setSlug("valid").build());
    }

    @Test
    void duplicateNormalizedSlugReturnsAlreadyExistsWithoutChangingTheFirstRow() {
        var original = client(channel).createCategory(CreateCategoryRequest.newBuilder().setName("Home Office").build());
        var duplicate = CreateCategoryRequest.newBuilder().setName("Other name").setSlug(" HOME-OFFICE ").build();

        assertThatThrownBy(() -> client(channel).createCategory(duplicate))
            .isInstanceOfSatisfying(StatusRuntimeException.class,
                failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.ALREADY_EXISTS));
        assertThat(storedCategories()).containsExactly(original);
    }

    @Test
    void concurrentEquivalentSlugsCommitOneCategory() throws Exception {
        var derived = CreateCategoryRequest.newBuilder().setName("  Home\t Office  ").build();
        var explicit = CreateCategoryRequest.newBuilder().setName("Other name").setSlug("HOME-OFFICE").build();
        var ready = new CountDownLatch(2);
        var secondChannel = openChannel();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> createWhenBothReady(channel, derived, ready));
            var second = executor.submit(() -> createWhenBothReady(secondChannel, explicit, ready));
            var attempts = List.of(first.get(12, TimeUnit.SECONDS), second.get(12, TimeUnit.SECONDS));

            assertThat(attempts).extracting(CreateAttempt::status)
                .containsExactlyInAnyOrder(Status.Code.OK, Status.Code.ALREADY_EXISTS);
            var winner = attempts.stream().filter(attempt -> attempt.status() == Status.Code.OK)
                .findFirst().orElseThrow().category();
            assertThat(winner.getSlug()).isEqualTo("home-office");
            assertThat(storedCategories()).containsExactly(winner);
        } finally {
            secondChannel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void emptyDatabaseReturnsAnEmptyList() {
        var response = client(channel).listCategories(ListCategoriesRequest.getDefaultInstance());

        assertThat(response.getCategoriesList()).isEmpty();
    }

    @Test
    void listsCategoriesInAscendingIdOrder() {
        jdbc.sql("""
            insert into categories (id, name, slug, updated_at)
            values (30, 'Garden', 'garden', now()), (10, 'Office', 'office', now()), (20, 'Home', 'home', now())
            """).update();

        var response = client(channel).listCategories(ListCategoriesRequest.getDefaultInstance());

        assertThat(response.getCategoriesList()).extracting(Category::getId).containsExactly(10L, 20L, 30L);
        assertThat(response.getCategoriesList()).extracting(Category::getSlug).containsExactly("office", "home", "garden");
    }

    @Test
    void newlyCreatedCategoriesWithTheSameNameAndDistinctSlugsAreImmediatelyVisible() {
        var first = client(channel).createCategory(CreateCategoryRequest.newBuilder().setName("Home Office").build());
        var second = client(channel).createCategory(CreateCategoryRequest.newBuilder()
            .setName("Home Office").setSlug("office-furniture").build());

        var response = client(channel).listCategories(ListCategoriesRequest.getDefaultInstance());

        assertThat(response.getCategoriesList()).containsExactly(first, second);
    }

    private static CreateAttempt createWhenBothReady(ManagedChannel channel, CreateCategoryRequest request,
                                                   CountDownLatch ready) throws InterruptedException {
        ready.countDown();
        if (!ready.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("Both clients must be ready to send their requests");
        }
        try {
            return new CreateAttempt(Status.Code.OK, client(channel).createCategory(request));
        } catch (StatusRuntimeException failure) {
            return new CreateAttempt(failure.getStatus().getCode(), null);
        }
    }

    private void assertInvalid(CreateCategoryRequest request) {
        assertThatThrownBy(() -> client(channel).createCategory(request))
            .isInstanceOfSatisfying(StatusRuntimeException.class,
                failure -> assertThat(failure.getStatus().getCode()).isEqualTo(Status.Code.INVALID_ARGUMENT));
        assertThat(storedCategories()).isEmpty();
    }

    private ManagedChannel openChannel() {
        return Grpc.newChannelBuilderForAddress("127.0.0.1", server.getPort(), InsecureChannelCredentials.create())
            .build();
    }

    private static ProductServiceGrpc.ProductServiceBlockingStub client(ManagedChannel channel) {
        return ProductServiceGrpc.newBlockingStub(channel).withDeadlineAfter(5, TimeUnit.SECONDS);
    }

    private List<Category> storedCategories() {
        return jdbc.sql("select id, name, slug from categories order by id")
            .query((rs, row) -> Category.newBuilder().setId(rs.getLong("id"))
                .setName(rs.getString("name")).setSlug(rs.getString("slug")).build())
            .list();
    }

    private record CreateAttempt(Status.Code status, Category category) {
    }
}
