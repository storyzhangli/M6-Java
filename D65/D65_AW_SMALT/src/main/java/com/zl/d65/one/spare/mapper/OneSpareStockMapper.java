package com.zl.d65.one.spare.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.zl.d65.one.spare.po.OneSpareStockPO;
import org.apache.ibatis.annotations.Mapper;

/**
 * 备件库存台账只读 Mapper（P3；工具链零业务写=S-05 断言对象：本 Mapper 在
 * {@code SpareStockTool} 调用链内仅出现 select 系方法，insert/update/delete 计数=0）。
 */
@Mapper
public interface OneSpareStockMapper extends BaseMapper<OneSpareStockPO> {
}
