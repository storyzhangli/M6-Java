package com.zl.d69.one.spare;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.zl.d69.access.PermissionScope;
import com.zl.d69.one.spare.mapper.OneSpareStockMapper;
import com.zl.d69.one.spare.po.OneSpareStockPO;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 备件库存台账查询服务（P3；T5 唯一数据源，MyBatis-Plus）。
 *
 * <p><b>S-07 谓词下推先于分页</b>：租户等值谓词进 SQL（WHERE），行级
 * {@link PermissionScope#matches} 兜底在内存过滤后才截断 limit——过滤动作恒在
 * limit 之前（源码行序即断言对象，单测 S-07 用例锚定本方法）。</p>
 *
 * <p><b>工具链零业务写（S-05）</b>：本服务只暴露查询与入库前校验静态位；
 * {@code one_spare_stock} 的写入仅由 temp_docs 装载脚本（TEST- 前缀合成数据）执行。</p>
 */
@Service
public class OneSpareStockService {

    /** 可用态四值封闭（S-02）：入库前校验位，装载脚本与单测共用。 */
    public static final Set<String> AVAILABILITY_ENUM =
            Set.of("IN_STOCK", "OUT_OF_STOCK", "UNKNOWN", "STALE");

    /** 行返回封顶（服务端裁剪位，模型不可扩，LLM06）。 */
    public static final int ROW_CAP = 20;

    /** 备件台账行无设备维度：行级 matches 的设备位以通配哨兵豁免（租户/部门仍生效）。 */
    private static final String DEVICE_WILDCARD = "*";

    private final OneSpareStockMapper mapper;

    public OneSpareStockService(OneSpareStockMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 谓词查询：partCode 精确 或 deviceModel 范围（Tool 层已保证二选一）；
     * scope 非空（enabled 态）→ SQL 租户等值下推 + 行级 matches 兜底，随后才 limit 截断。
     */
    public List<OneSpareStockPO> query(String partCode, String deviceModel, PermissionScope scope) {
        QueryWrapper<OneSpareStockPO> w = new QueryWrapper<>();
        if (scope != null) {
            w.eq("tenant_id", scope.tenantId()); // SQL 下推位（先于任何内存动作）
        }
        if (partCode != null && !partCode.isBlank()) {
            w.eq("part_code", partCode);
        }
        if (deviceModel != null && !deviceModel.isBlank()) {
            w.eq("device_model", deviceModel);
        }
        w.orderByDesc("stock_updated_at");
        List<OneSpareStockPO> rows = mapper.selectList(w);
        List<OneSpareStockPO> visible = new ArrayList<>(rows.size());
        for (OneSpareStockPO po : rows) {
            // 行级兜底（dept 通配/精确语义由唯一代数实现，防漂移）——仍在截断之前
            if (scope == null || scope.matches(po.getTenantId(), po.getDeptId(), DEVICE_WILDCARD)) {
                visible.add(po);
            }
            if (visible.size() >= ROW_CAP) { // limit 截断位：必须位于过滤循环之后
                break;
            }
        }
        return visible;
    }

    /** 入库前四值校验（S-02）：越界抛 IAE，装载脚本禁绕过。 */
    public static void assertAvailability(String availability) {
        if (!AVAILABILITY_ENUM.contains(availability)) {
            throw new IllegalArgumentException(
                    "availability 越出四值封闭集: " + availability);
        }
    }
}
