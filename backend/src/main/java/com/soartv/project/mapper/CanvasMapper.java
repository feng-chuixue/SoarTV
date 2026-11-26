package com.soartv.project.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.soartv.project.entity.Canvas;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

public interface CanvasMapper extends BaseMapper<Canvas> {

    /**
     * 带版本比对的保存：只有库里版本仍等于客户端 baseVersion 才更新，返回 0 表示被他人改过。
     * 版本自增和视口更新放在同一条 UPDATE 里，避免"先查后写"的竞态。
     */
    @Update("UPDATE canvas SET version = version + 1, viewport = #{viewport} "
            + "WHERE id = #{id} AND version = #{baseVersion} AND deleted = 0")
    int bumpVersionWithViewport(@Param("id") Long id, @Param("baseVersion") int baseVersion,
                                @Param("viewport") String viewport);

    @Update("UPDATE canvas SET version = version + 1 WHERE id = #{id} AND version = #{baseVersion} AND deleted = 0")
    int bumpVersion(@Param("id") Long id, @Param("baseVersion") int baseVersion);

    /** 不校验版本（导入、兼容老客户端）：只把版本推上去，让其他人下次保存能发现变化。 */
    @Update("UPDATE canvas SET version = version + 1, viewport = #{viewport} WHERE id = #{id} AND deleted = 0")
    int bumpVersionUncheckedWithViewport(@Param("id") Long id, @Param("viewport") String viewport);

    @Update("UPDATE canvas SET version = version + 1 WHERE id = #{id} AND deleted = 0")
    int bumpVersionUnchecked(@Param("id") Long id);

    @Select("SELECT version FROM canvas WHERE id = #{id}")
    Integer selectVersion(@Param("id") Long id);
}
