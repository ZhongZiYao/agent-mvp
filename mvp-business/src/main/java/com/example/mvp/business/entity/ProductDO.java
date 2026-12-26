package com.example.mvp.business.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/**
 * 商品（售前商品域）—— 对应 {@code cs_product} 表。
 *
 * <p><b>⚠️ 本表只登记「库里有什么」</b>：{@code params} 是一段自由文本，
 * 里面写了什么就返回什么，<b>没写就等于没有</b>。
 * 售前场景里最贵的幻觉是「按同类商品推测参数」——
 * 库里没登记的颜色 / 质保 / 续航，工具里一个字都不能替商品补上。</p>
 *
 * <p><b>⚠️ 商品是公共数据</b>：本表<b>不按用户过滤</b>
 * （与用户级数据 {@code cs_user_coupon} 相反）——
 * 同一份商品目录对所有用户一致，没有「谁能看到哪个商品」这回事。</p>
 *
 * <p><b>为什么参数放一个 TEXT 字段而不是拆成规格表</b>：
 * 规格是<b>各品类各不同</b>的（耳机讲续航、台灯讲显色指数、咖啡机讲压力），
 * 拆成列就等于给「最常见的几种参数」建表，
 * 新品类一进来就得改表结构 + 改代码 + 迁移三处。文本块 + 按品类展示更省。</p>
 */
@TableName("cs_product")
public class ProductDO {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 商品号（形如 P1001，对外唯一标识）。 */
    private String productNo;

    /** 商品名。 */
    private String name;

    /** 类目（耳机 / 咖啡机 / 服饰 / 灯具 / 家居 / 礼品…）。 */
    private String category;

    /** 商品简介。 */
    private String description;

    /** 品牌。 */
    private String brand;

    /** 规格参数（自由文本；空 = 未登记）。 */
    private String params;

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

    public String getProductNo() {
        return productNo;
    }

    public void setProductNo(String productNo) {
        this.productNo = productNo;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getCategory() {
        return category;
    }

    public void setCategory(String category) {
        this.category = category;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getBrand() {
        return brand;
    }

    public void setBrand(String brand) {
        this.brand = brand;
    }

    public String getParams() {
        return params;
    }

    public void setParams(String params) {
        this.params = params;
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
