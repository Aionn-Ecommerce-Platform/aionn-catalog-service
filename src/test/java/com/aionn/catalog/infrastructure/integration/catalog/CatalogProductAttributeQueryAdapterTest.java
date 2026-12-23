package com.aionn.catalog.infrastructure.integration.catalog;

import com.aionn.catalog.application.dto.product.result.ProductResult;
import com.aionn.catalog.application.mapper.ProductResultMapper;
import com.aionn.catalog.application.port.out.merchant.MerchantPersistencePort;
import com.aionn.catalog.application.port.out.product.ProductPersistencePort;
import com.aionn.catalog.domain.model.Merchant;
import com.aionn.catalog.domain.model.Product;
import com.aionn.catalog.domain.model.ProductVariant;
import com.aionn.catalog.domain.valueobject.ProductStatus;
import com.aionn.contracts.port.catalog.CatalogProductAttributeQueryPort.ProductAttributeView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CatalogProductAttributeQueryAdapterTest {

    private static final Instant NOW = Instant.parse("2026-12-23T10:00:00Z");

    @Mock
    private ProductPersistencePort productPersistencePort;
    @Mock
    private ProductResultMapper productResultMapper;
    @Mock
    private MerchantPersistencePort merchantPersistencePort;

    private CatalogProductAttributeQueryAdapter adapter;

    @BeforeEach
    void setUp() {
        adapter = new CatalogProductAttributeQueryAdapter(productPersistencePort, productResultMapper,
                merchantPersistencePort);
    }

    private static Product product(String id, ProductStatus status) {
        Product product = mock(Product.class);
        org.mockito.Mockito.lenient().when(product.getProductId()).thenReturn(id);
        org.mockito.Mockito.lenient().when(product.getStatus()).thenReturn(status);
        return product;
    }

    private static ProductResult.Variant variant(String skuId, String price, String original, String currency) {
        return new ProductResult.Variant(skuId, Map.of(), price == null ? null : new BigDecimal(price),
                original == null ? null : new BigDecimal(original), currency, 500, null, null, null);
    }

    private static ProductResult result(String productId, String merchantId, List<ProductResult.Variant> variants,
            List<String> images) {
        return new ProductResult(productId, merchantId, "Product " + productId, "B1", List.of("C1"), images,
                List.of("tag"), Map.of("color", "black"), variants, "desc", "PUBLISHED", NOW, NOW,
                7L, false, 4.5, 3L, "slug", null, null);
    }

    private static Merchant merchant() {
        Merchant merchant = mock(Merchant.class);
        org.mockito.Mockito.lenient().when(merchant.getProvinceCode()).thenReturn("79");
        org.mockito.Mockito.lenient().when(merchant.getProvinceName()).thenReturn("HCM");
        return merchant;
    }

    @Test
    void findByProductIdBuildsTheViewFromTheCheapestVariantAndTheMerchant() {
        Product product = product("P1", ProductStatus.PUBLISHED);
        ProductResult result = result("P1", "M1", List.of(
                variant("S1", null, null, "VND"),
                variant("S2", "120", "150", "VND"),
                variant("S3", "90", "110", "VND"),
                variant("S4", "200", "250", "VND")), List.of("img-1", "img-2"));
        when(productPersistencePort.findById("P1")).thenReturn(Optional.of(product));
        when(productResultMapper.toResult(product)).thenReturn(result);
        Merchant m1 = merchant();
        when(merchantPersistencePort.findById("M1")).thenReturn(Optional.of(m1));

        ProductAttributeView view = adapter.findByProductId("P1").orElseThrow();

        assertThat(view.productId()).isEqualTo("P1");
        assertThat(view.skuIds()).containsExactly("S1", "S2", "S3", "S4");
        assertThat(view.priceFrom()).isEqualByComparingTo("90");
        assertThat(view.originalPriceFrom()).isEqualByComparingTo("110");
        assertThat(view.currency()).isEqualTo("VND");
        assertThat(view.imageUrl()).isEqualTo("img-1");
        assertThat(view.provinceCode()).isEqualTo("79");
        assertThat(view.provinceName()).isEqualTo("HCM");
        assertThat(view.rating()).isEqualTo(4.5);
        assertThat(view.reviewCount()).isEqualTo(3L);
        assertThat(view.soldCount()).isEqualTo(7L);
    }

    @Test
    void findByProductIdIgnoresDraftProductsAndMissingMerchants() {
        Product draft = product("P2", ProductStatus.DRAFT);
        when(productPersistencePort.findById("P2")).thenReturn(Optional.of(draft));
        assertThat(adapter.findByProductId("P2")).isEmpty();

        Product published = product("P3", ProductStatus.PUBLISHED);
        ProductResult result = result("P3", null, List.of(variant("S1", "10", null, "VND")), List.of());
        when(productPersistencePort.findById("P3")).thenReturn(Optional.of(published));
        when(productResultMapper.toResult(published)).thenReturn(result);

        ProductAttributeView view = adapter.findByProductId("P3").orElseThrow();
        assertThat(view.imageUrl()).isNull();
        assertThat(view.provinceCode()).isNull();
        assertThat(view.originalPriceFrom()).isNull();

        when(productPersistencePort.findById("P4")).thenReturn(Optional.empty());
        assertThat(adapter.findByProductId("P4")).isEmpty();
    }

    @Test
    void findByProductIdsReturnsEmptyForEmptyInputAndBluePublishedItemsOtherwise() {
        assertThat(adapter.findByProductIds(null)).isEmpty();
        assertThat(adapter.findByProductIds(List.of())).isEmpty();

        Product published = product("P1", ProductStatus.PUBLISHED);
        Product draft = product("P2", ProductStatus.DRAFT);
        ProductResult result = result("P1", "M1", List.of(variant("S1", "10", "12", "VND")), List.of("img"));
        when(productPersistencePort.findAllByIds(Set.of("P1", "P2"))).thenReturn(List.of(published, draft));
        when(productResultMapper.toResults(List.of(published))).thenReturn(List.of(result));
        Merchant m1 = merchant();
        when(merchantPersistencePort.findByIds(Set.of("M1"))).thenReturn(Map.of("M1", m1));

        Map<String, ProductAttributeView> views = adapter.findByProductIds(Set.of("P1", "P2"));

        assertThat(views).containsOnlyKeys("P1");
        assertThat(views.get("P1").provinceName()).isEqualTo("HCM");
    }

    @Test
    void findByProductIdsToleratesAMissingMerchantMap() {
        Product published = product("P1", ProductStatus.PUBLISHED);
        ProductResult result = result("P1", "M1", List.of(variant("S1", "10", "12", "VND")), List.of("img"));
        when(productPersistencePort.findAllByIds(Set.of("P1"))).thenReturn(List.of(published));
        when(productResultMapper.toResults(List.of(published))).thenReturn(List.of(result));
        when(merchantPersistencePort.findByIds(Set.of("M1"))).thenReturn(null);

        ProductAttributeView view = adapter.findByProductIds(Set.of("P1")).get("P1");

        assertThat(view.provinceCode()).isNull();
    }

    @Test
    void findProductIdBySkuIdHandlesBlankInputAndSkipsDraftProducts() {
        assertThat(adapter.findProductIdBySkuId(null)).isEmpty();
        assertThat(adapter.findProductIdBySkuId("  ")).isEmpty();

        Product draft = product("P2", ProductStatus.DRAFT);
        Product published = product("P1", ProductStatus.PUBLISHED);
        when(productPersistencePort.findAllBySkuIds(List.of("S1"))).thenReturn(List.of(draft, published));

        assertThat(adapter.findProductIdBySkuId("S1")).contains("P1");
    }

    @Test
    void findProductIdsBySkuIdsMapsOnlyRequestedSkusOfPublishedProducts() {
        assertThat(adapter.findProductIdsBySkuIds(null)).isEmpty();
        assertThat(adapter.findProductIdsBySkuIds(List.of())).isEmpty();

        Product draft = product("P2", ProductStatus.DRAFT);
        ProductVariant draftVariant = mock(ProductVariant.class);
        org.mockito.Mockito.lenient().when(draftVariant.skuId()).thenReturn("S9");
        org.mockito.Mockito.lenient().when(draft.variants()).thenReturn(List.of(draftVariant));
        Product published = product("P1", ProductStatus.PUBLISHED);
        ProductVariant v1 = mock(ProductVariant.class);
        ProductVariant v2 = mock(ProductVariant.class);
        ProductVariant v3 = mock(ProductVariant.class);
        when(v1.skuId()).thenReturn("S1");
        when(v2.skuId()).thenReturn("S2");
        when(v3.skuId()).thenReturn("S3");
        when(published.variants()).thenReturn(List.of(v1, v2, v3));
        when(productPersistencePort.findAllBySkuIds(List.of("S1", "S3", "S9"))).thenReturn(List.of(draft, published));

        assertThat(adapter.findProductIdsBySkuIds(List.of("S1", "S3", "S9")))
                .containsExactly(Map.entry("S1", "P1"), Map.entry("S3", "P1"));
    }

    @Test
    void findByCategoriesOrBrandsValidatesTheFilterAndMapsPublishedResults() {
        assertThat(adapter.findByCategoriesOrBrands(null, null, 5)).isEmpty();
        assertThat(adapter.findByCategoriesOrBrands(List.of(), List.of(), 0)).isEmpty();

        Product published = product("P1", ProductStatus.PUBLISHED);
        Product draft = product("P2", ProductStatus.DRAFT);
        ProductResult result = result("P1", "M1", List.of(variant("S1", "10", null, "VND")), null);
        org.mockito.Mockito.lenient().when(merchantPersistencePort.findByIds(Set.of("M1"))).thenReturn(Map.of());
        when(productPersistencePort.findPersonalizedProducts(List.of(), List.of("B1"), 1))
                .thenReturn(List.of(draft, published));
        when(productResultMapper.toResults(List.of(published))).thenReturn(List.of(result));

        List<ProductAttributeView> views = adapter.findByCategoriesOrBrands(null, List.of("B1"), 0);

        assertThat(views).hasSize(1);
        assertThat(views.get(0).productId()).isEqualTo("P1");
        assertThat(views.get(0).imageUrl()).isNull();
    }

    @Test
    void findRecentlyPublishedClampsTheLimitAndMapsResults() {
        Product published = product("P1", ProductStatus.PUBLISHED);
        Product draft = product("P2", ProductStatus.DRAFT);
        ProductResult result = result("P1", "M1", List.of(variant("S1", "10", null, "VND")), List.of("img"));
        org.mockito.Mockito.lenient().when(merchantPersistencePort.findByIds(Set.of("M1"))).thenReturn(Map.of());
        when(productPersistencePort.findPublished(1, 0)).thenReturn(List.of(draft, published));
        when(productResultMapper.toResults(List.of(published))).thenReturn(List.of(result));

        List<ProductAttributeView> views = adapter.findRecentlyPublished(0);

        assertThat(views).hasSize(1);
        assertThat(views.get(0).productId()).isEqualTo("P1");
    }
}
