package com.vllm.gateway.repository;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

/**
 * 轻量列迁移：为已存在的表补列（SQLite 的 CREATE TABLE IF NOT EXISTS 不会新增列）。
 * 表名/列名为内部硬编码常量，使用 ${} 直接拼接（无外部输入）。
 */
@Mapper
public interface ColumnMigrationMapper {

    @Select("PRAGMA table_info(${table})")
    List<Map<String, Object>> tableInfo(@Param("table") String table);

    @Update("ALTER TABLE ${table} ADD COLUMN ${column} ${definition}")
    void addColumn(@Param("table") String table,
                   @Param("column") String column,
                   @Param("definition") String definition);

    @Select("SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name=#{table}")
    Long tableExists(@Param("table") String table);
}
