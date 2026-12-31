package cn.procsl.ping.boot.product.api;

import cn.procsl.ping.boot.product.domain.Product;
import cn.procsl.ping.boot.web.cipher.id.SecurityId;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.Collection;
import java.util.List;

@Slf4j
@Validated
@RestController
@RequestMapping
@RequiredArgsConstructor
public class ProductController {

    final JpaRepository<Product, Long> jpaRepository;

    @PostMapping("/v1/products/{id}")
    public void publishProduct(@PathVariable(name = "id") @SecurityId(scope = "product") Long product) {
        log.debug("发布商品: {}", product);
    }

    @PostMapping("/v1/products")
    public void createProduct(@RequestBody ProductDTO productDTO) {
        log.debug("创建商品1: {}", productDTO);
    }

    @PutMapping("/v1/products")
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
        content = @Content(
            examples = @ExampleObject(value = "[\"Q0GgEiBbxEB4kCNHheTNb\"]"),
            array = @ArraySchema(
                schema = @Schema(implementation = String.class,
                    example = "Q0GgEiBbxEB4kCNHheTNb", minLength = 22, maxLength = 22),
                uniqueItems = true)))
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void createProduct2(@RequestBody @SecurityId(scope = "product") @Validated @NotEmpty Collection<@NotNull Long> ids) {
        log.debug("创建商品2: {}", ids);
    }

    @PatchMapping("/v1/products")
    public void createProduct3(@RequestBody List<String> productDTO) {
        log.debug("创建商品: {}", productDTO);
    }

    @GetMapping("/v1/products")
    public ProductDTO findProduct(@RequestParam(required = false) @SecurityId(scope = "product") Long id) {
        return new ProductDTO(id, "你好啊");
    }


}
