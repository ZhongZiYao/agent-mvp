package com.example.mvp.business.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 商品规格（SKU）—— 对应 {@code cs_product_sku} 表。
 *
 * <p><b>为什么要拆 SKU 表</b>：价格与库存<b>长在规格上</b>，不长在商品上。
 * 同一款耳机的黑色 / 白色可以一个缺货、一个有货，两条价格还可能不同；
 * 把库存挂在商品上就只能整件同进同出。</p>
 *
 * <p><b>⚠️ 库存口径</b>：{@code stock} 是<b>当前库存数</b>，
 * 0 就是<b>当前无货</b>；本表<b>不存预计到货日期</b> ——
 * 到货排期在仓库系统里，工具查不到就别编。</p>
 *
 * <p><b>⚠️ SKU 是公共数据</b>：与 {@link ProductDO} 同理，不按用户过滤。</p>
 */
@TableName("cs_product_sku")
public class ProductSkuDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** SKU 号（形如 S100101，全局唯一）。 */
    private String skuNo;

    /** 所属商品号。 */
    private String productNo;

    /** 规格描述（如「黑色 / 32GB / 国标版」）。 */
    private String spec;

    /** 售价。 */
    private BigDecimal price;

    /** 当前库存数（0 = 当前无货）。 */
    private Integer stock;

    /** 状态：ON_SALE（在售）/ OFF_SALE（下架）。 */
    private String status;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getSkuNo() {
        return skuNo;
    }

    public void setSkuNo(String skuNo) {
        this.skuNo = skuNo;
    }

    public String getProductNo() {
        return productNo;
    }

    public void setProductNo(String productNo) {
        this.productNo = productNo;
    }

    public String getSpec() {
        return spec;
    }

    public void setSpec(String spec) {
        this.spec = spec;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public void setPrice(BigDecimal price) {
        this.price = price;
    }

    public Integer getStock() {
        return stock;
    }

    public void setStock(Integer stock) {
        this.stock = stock;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }

    public LocalDateTime getUpdateTime() {
        return updateTime;
    }

    public void setUpdateTime(LocalDateTime updateTime) {
        this.updateTime = updateTime;
    }
}
