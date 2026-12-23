package com.zl.d70.one.spare.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 备件库存台账 PO（授权②新建表 {@code one_spare_stock}；H12 命名令：one_ 前缀、
 * 无代际号；列面=任务书 §8.1 草案逐列）。
 *
 * <p><b>语义红线</b>：{@code quantity} 的 <b>NULL=未知</b> 与 <b>0=零库存</b> 语义不同且
 * 禁折叠（KP10/S-02，笔记 §三）；{@code stock_updated_at} 为库存<b>实际变动时刻</b>，
 * 与 created_at/updated_at（行写入/修改时刻）三列分离并存，禁互相顶替（S-04 判定基座）；
 * {@code tenant_id}/{@code dept_id} 为服务端权限键，禁入工具出参（H3）。</p>
 */
@Data
@TableName("one_spare_stock")
public class OneSpareStockPO {

    /** 代理主键。 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 业务标识（服务端生成，唯一）。 */
    private String stockRecordId;

    /** 备件编码（T5 精确谓词）。 */
    private String partCode;

    /** 备件名称。 */
    private String partName;

    /** 适配设备型号（T5 范围谓词）。 */
    private String deviceModel;

    /** 可用态四值封闭：IN_STOCK/OUT_OF_STOCK/UNKNOWN/STALE（S-02 入库前校验）。 */
    private String availability;

    /** 数量：NULL=未知、0=零库存，禁折叠（KP10）。 */
    private Integer quantity;

    /** 计量单位，与 quantity 成对（S-03，禁裸数字）。 */
    private String quantityUnit;

    /** 库存实际变动时刻（≠created_at/updated_at）。 */
    private LocalDateTime stockUpdatedAt;

    /** 新鲜度窗口毫秒（STALE 判定参数，禁入出参）。 */
    private Long freshnessTtlMs;

    /** 来源系统标识。 */
    private String sourceSystem;

    /** 租户权限键（H3 禁入出参）。 */
    private String tenantId;

    /** 部门权限键（H3 禁入出参）。 */
    private String deptId;

    /** 行内容哈希（台账一致性位）。 */
    private String contentHash;

    /** 行创建时刻（台账管理语义，≠stockUpdatedAt）。 */
    private LocalDateTime createdAt;

    /** 行修改时刻（台账管理语义，≠stockUpdatedAt）。 */
    private LocalDateTime updatedAt;
}
