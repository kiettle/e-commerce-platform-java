package com.ecommerce.platform;

import java.util.List;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

class ArchitectureTest {

    private static final List<String> SERVICE_PACKAGES = List.of(
        "com.ecommerce.platform.gateway",
        "com.ecommerce.platform.product",
        "com.ecommerce.platform.inventory",
        "com.ecommerce.platform.cart",
        "com.ecommerce.platform.order");

    private static final JavaClasses CLASSES = new ClassFileImporter()
        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
        .importPackages("com.ecommerce.platform");

    @Test
    void domainIsIndependentOfFrameworksAndOuterLayers() {
        noClasses().that().resideInAPackage("..domain..")
            .should().dependOnClassesThat().resideInAnyPackage(
                "org.springframework..", "jakarta.persistence..", "org.hibernate..",
                "io.grpc..", "com.google.protobuf..", "org.apache.kafka..",
                "ecommerce.events.v1..", "order..", "product..",
                "java.sql..", "javax.sql..", "..application..", "..adapter..", "..config..")
            .allowEmptyShould(true)
            .check(CLASSES);
    }

    @Test
    void applicationWorksThroughPorts() {
        noClasses().that().resideInAPackage("..application..")
            .should().dependOnClassesThat().resideInAnyPackage("..adapter..", "io.grpc..",
                "com.google.protobuf..", "ecommerce.events.v1..", "order..", "product..", "org.apache.kafka..")
            .allowEmptyShould(true)
            .check(CLASSES);
    }

    @Test
    void servicesDoNotImportEachOthersImplementation() {
        assertThat(CLASSES).extracting(JavaClass::getPackageName).containsAll(SERVICE_PACKAGES);

        for (String servicePackage : SERVICE_PACKAGES) {
            var otherServices = SERVICE_PACKAGES.stream()
                .filter(other -> !other.equals(servicePackage))
                .map(other -> other + "..")
                .toArray(String[]::new);
            noClasses().that().resideInAPackage(servicePackage + "..")
                .should().dependOnClassesThat().resideInAnyPackage(otherServices)
                .check(CLASSES);
        }
    }
}
