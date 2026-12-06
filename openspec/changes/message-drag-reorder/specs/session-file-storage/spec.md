# Spec Delta

## MODIFIED Requirements

### Requirement: 每个对话一个文件

每个未删除对话 SHALL 持久化为独立文件 `session-<sessionId>-<20 位 generation>.json`。该文件 SHALL 包含该对话的会话信息、全部消息、消息手动顺序、整理结果、编辑历史、引用、气泡格式、以该对话为目标的合并关系、整理状态、消息合并记录与整理文档。系统 MUST NOT 再写出包含全部对话的整库快照文件。

全局服务配置 SHALL 保存在独立的 `settings-<generation>.json` 中，MUST NOT 复制到每个对话文件。

#### Scenario: 两个对话产生两个文件
- **WHEN** 用户创建两个对话并分别发送消息
- **THEN** 记录目录中出现两个以各自 sessionId 命名的会话 JSON，每次保存只更新发生变化的对话文件

#### Scenario: 全局设置不重复保存
- **WHEN** 用户保存服务配置
- **THEN** 配置写入设置文件，各会话文件不包含服务配置副本

#### Scenario: 保存手动顺序
- **WHEN** 用户在同一天内拖动排序消息后保存该对话
- **THEN** 新的会话文件包含按展示顺序排列的消息 ID 列表，重启后仍能恢复该顺序，并在展示时按本地日期分组

## ADDED Requirements

### Requirement: 手动顺序字段向后兼容

会话文件中的消息手动顺序 SHALL 为可选字段；缺失或为空时系统 MUST 按消息创建时间与 ID 升序恢复。读取旧文件和旧 generation 时 MUST NOT 因缺少该字段而失败，保存后也不得丢失已有顺序。

#### Scenario: 读取没有手动顺序的旧文件
- **WHEN** 应用打开升级前生成、不含手动顺序字段的会话文件
- **THEN** 该对话正常恢复，消息按创建时间与 ID 升序展示

#### Scenario: 手动顺序与旧代数回退
- **WHEN** 最新会话文件损坏而旧 generation 不含手动顺序字段
- **THEN** 回退后的对话可正常读取，并按创建时间与 ID 升序展示