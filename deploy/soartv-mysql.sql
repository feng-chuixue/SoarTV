-- MySQL dump 10.13  Distrib 8.0.32, for macos13 (x86_64)
--
-- Host: 127.0.0.1    Database: soartv_template
-- ------------------------------------------------------
-- Server version	8.0.32

/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET @OLD_CHARACTER_SET_RESULTS=@@CHARACTER_SET_RESULTS */;
/*!40101 SET @OLD_COLLATION_CONNECTION=@@COLLATION_CONNECTION */;
/*!50503 SET NAMES utf8mb4 */;
/*!40103 SET @OLD_TIME_ZONE=@@TIME_ZONE */;
/*!40103 SET TIME_ZONE='+00:00' */;
/*!40014 SET @OLD_UNIQUE_CHECKS=@@UNIQUE_CHECKS, UNIQUE_CHECKS=0 */;
/*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;
/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
/*!40111 SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0 */;

--
-- Table structure for table `app_setting`
--

DROP TABLE IF EXISTS `app_setting`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `app_setting` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `scope` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '作用域，如 storage / reference-transport / channel-plugins',
  `payload` json DEFAULT NULL,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_scope` (`user_id`,`scope`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户级设置';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `app_setting`
--

LOCK TABLES `app_setting` WRITE;
/*!40000 ALTER TABLE `app_setting` DISABLE KEYS */;
/*!40000 ALTER TABLE `app_setting` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `asset`
--

DROP TABLE IF EXISTS `asset`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `asset` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `project_id` bigint DEFAULT NULL,
  `type` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'IMAGE/VIDEO/AUDIO/TEXT',
  `name` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `url` varchar(1024) COLLATE utf8mb4_unicode_ci NOT NULL,
  `thumb_url` varchar(1024) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `mime` varchar(128) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `size_bytes` bigint NOT NULL DEFAULT '0',
  `width` int DEFAULT NULL,
  `height` int DEFAULT NULL,
  `duration_seconds` int DEFAULT NULL,
  `source` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'UPLOAD' COMMENT 'UPLOAD/GENERATED',
  `meta` json DEFAULT NULL,
  `deleted` tinyint NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_asset_user` (`user_id`,`created_at`),
  KEY `idx_asset_project` (`project_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='素材资产';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `asset`
--

LOCK TABLES `asset` WRITE;
/*!40000 ALTER TABLE `asset` DISABLE KEYS */;
/*!40000 ALTER TABLE `asset` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `canvas`
--

DROP TABLE IF EXISTS `canvas`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `canvas` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `project_id` bigint NOT NULL,
  `name` varchar(200) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '画布 1',
  `viewport` json DEFAULT NULL COMMENT '{x,y,zoom}',
  `sort` int NOT NULL DEFAULT '0',
  `deleted` tinyint NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `version` int NOT NULL DEFAULT '1' COMMENT '乐观锁版本号，每次保存 +1',
  `cloud_canvas_id` bigint DEFAULT NULL COMMENT '云端画布 id，快照推送到云端时用它寻址',
  PRIMARY KEY (`id`),
  KEY `idx_canvas_project` (`project_id`),
  KEY `idx_canvas_cloud` (`cloud_canvas_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='画板';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `canvas`
--

LOCK TABLES `canvas` WRITE;
/*!40000 ALTER TABLE `canvas` DISABLE KEYS */;
/*!40000 ALTER TABLE `canvas` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `canvas_edge`
--

DROP TABLE IF EXISTS `canvas_edge`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `canvas_edge` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `canvas_id` bigint NOT NULL,
  `edge_key` varchar(120) COLLATE utf8mb4_unicode_ci NOT NULL,
  `source_key` varchar(80) COLLATE utf8mb4_unicode_ci NOT NULL,
  `target_key` varchar(80) COLLATE utf8mb4_unicode_ci NOT NULL,
  `source_handle` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `target_handle` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `label` varchar(128) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `data` json DEFAULT NULL,
  `deleted` tinyint NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_edge_key` (`canvas_id`,`edge_key`),
  KEY `idx_edge_canvas` (`canvas_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='画布连线';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `canvas_edge`
--

LOCK TABLES `canvas_edge` WRITE;
/*!40000 ALTER TABLE `canvas_edge` DISABLE KEYS */;
/*!40000 ALTER TABLE `canvas_edge` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `canvas_node`
--

DROP TABLE IF EXISTS `canvas_node`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `canvas_node` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `canvas_id` bigint NOT NULL,
  `node_key` varchar(80) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '前端稳定 id',
  `type` varchar(24) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'TEXT/IMAGE/VIDEO/AUDIO/STORYBOARD',
  `title` varchar(200) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `x` double NOT NULL DEFAULT '0',
  `y` double NOT NULL DEFAULT '0',
  `width` double DEFAULT NULL,
  `height` double DEFAULT NULL,
  `z_index` int NOT NULL DEFAULT '0',
  `status` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'IDLE' COMMENT 'IDLE/RUNNING/DONE/ERROR',
  `data` json DEFAULT NULL,
  `deleted` tinyint NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_node_key` (`canvas_id`,`node_key`),
  KEY `idx_node_canvas` (`canvas_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='画布节点';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `canvas_node`
--

LOCK TABLES `canvas_node` WRITE;
/*!40000 ALTER TABLE `canvas_node` DISABLE KEYS */;
/*!40000 ALTER TABLE `canvas_node` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `canvas_snapshot`
--

DROP TABLE IF EXISTS `canvas_snapshot`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `canvas_snapshot` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `canvas_id` bigint NOT NULL,
  `version` int NOT NULL COMMENT '对应 canvas.version，同一版本只存一份',
  `payload` longtext COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '整图 JSON：{nodes,edges,viewport}',
  `node_count` int NOT NULL DEFAULT '0',
  `byte_size` int NOT NULL DEFAULT '0',
  `uploaded_by` bigint DEFAULT NULL COMMENT '上传者 user_id，用于区分谁的最后一次改动',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_snapshot_canvas_version` (`canvas_id`,`version`),
  KEY `idx_snapshot_canvas` (`canvas_id`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='画布快照';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `canvas_snapshot`
--

LOCK TABLES `canvas_snapshot` WRITE;
/*!40000 ALTER TABLE `canvas_snapshot` DISABLE KEYS */;
/*!40000 ALTER TABLE `canvas_snapshot` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `flyway_schema_history`
--

DROP TABLE IF EXISTS `flyway_schema_history`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `flyway_schema_history` (
  `installed_rank` int NOT NULL,
  `version` varchar(50) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `description` varchar(200) COLLATE utf8mb4_unicode_ci NOT NULL,
  `type` varchar(20) COLLATE utf8mb4_unicode_ci NOT NULL,
  `script` varchar(1000) COLLATE utf8mb4_unicode_ci NOT NULL,
  `checksum` int DEFAULT NULL,
  `installed_by` varchar(100) COLLATE utf8mb4_unicode_ci NOT NULL,
  `installed_on` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `execution_time` int NOT NULL,
  `success` tinyint(1) NOT NULL,
  PRIMARY KEY (`installed_rank`),
  KEY `flyway_schema_history_s_idx` (`success`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `flyway_schema_history`
--

LOCK TABLES `flyway_schema_history` WRITE;
/*!40000 ALTER TABLE `flyway_schema_history` DISABLE KEYS */;
INSERT INTO `flyway_schema_history` VALUES (1,'1','init schema','SQL','V1__init_schema.sql',-1606018892,'root','2026-11-26 06:57:13',73,1),(2,'2','seed roles','SQL','V2__seed_roles.sql',303784012,'root','2026-11-26 06:57:13',2,1),(3,'3','skills','SQL','V3__skills.sql',765208335,'root','2026-11-26 06:57:13',22,1),(4,'4','model defaults','SQL','V4__model_defaults.sql',343024972,'root','2026-11-26 06:57:13',7,1),(5,'5','widen canvas keys','SQL','V5__widen_canvas_keys.sql',985219982,'root','2026-11-26 06:57:13',24,1),(6,'6','app settings','SQL','V6__app_settings.sql',460938394,'root','2026-11-26 06:57:13',6,1),(7,'7','plugin registry','SQL','V7__plugin_registry.sql',1249171924,'root','2026-11-26 06:57:13',5,1),(8,'8','fix video model capability','SQL','V8__fix_video_model_capability.sql',-1217704403,'root','2026-11-26 06:57:13',1,1),(9,'9','project member','SQL','V9__project_member.sql',-1876504880,'root','2026-11-26 06:57:13',12,1),(10,'10','canvas snapshot','SQL','V10__canvas_snapshot.sql',1480391840,'root','2026-11-26 06:57:13',6,1),(11,'11','cloud binding','SQL','V11__cloud_binding.sql',1720939050,'root','2026-11-26 06:57:14',17,1);
/*!40000 ALTER TABLE `flyway_schema_history` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `generation_job`
--

DROP TABLE IF EXISTS `generation_job`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `generation_job` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `project_id` bigint DEFAULT NULL,
  `canvas_id` bigint DEFAULT NULL,
  `node_key` varchar(40) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `capability` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'TEXT/IMAGE/VIDEO/AUDIO',
  `channel_id` bigint NOT NULL,
  `model_key` varchar(160) COLLATE utf8mb4_unicode_ci NOT NULL,
  `prompt` text COLLATE utf8mb4_unicode_ci,
  `params` json DEFAULT NULL,
  `status` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'QUEUED' COMMENT 'QUEUED/RUNNING/SUCCEEDED/FAILED/CANCELED',
  `progress` int NOT NULL DEFAULT '0',
  `result_text` mediumtext COLLATE utf8mb4_unicode_ci,
  `result_asset_id` bigint DEFAULT NULL,
  `error_message` varchar(1000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `retry_count` int NOT NULL DEFAULT '0',
  `started_at` datetime DEFAULT NULL,
  `finished_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_job_user` (`user_id`,`created_at`),
  KEY `idx_job_status` (`status`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='生成任务';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `generation_job`
--

LOCK TABLES `generation_job` WRITE;
/*!40000 ALTER TABLE `generation_job` DISABLE KEYS */;
/*!40000 ALTER TABLE `generation_job` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `model_channel`
--

DROP TABLE IF EXISTS `model_channel`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `model_channel` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `name` varchar(128) COLLATE utf8mb4_unicode_ci NOT NULL,
  `protocol` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'OPENAI' COMMENT 'OPENAI/ANTHROPIC/GEMINI/CUSTOM',
  `base_url` varchar(512) COLLATE utf8mb4_unicode_ci NOT NULL,
  `api_key_cipher` varchar(1024) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT 'AES-GCM 密文',
  `enabled` tinyint NOT NULL DEFAULT '1',
  `is_default` tinyint NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_channel_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='模型渠道';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `model_channel`
--

LOCK TABLES `model_channel` WRITE;
/*!40000 ALTER TABLE `model_channel` DISABLE KEYS */;
/*!40000 ALTER TABLE `model_channel` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `model_entry`
--

DROP TABLE IF EXISTS `model_entry`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `model_entry` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `channel_id` bigint NOT NULL,
  `model_key` varchar(160) COLLATE utf8mb4_unicode_ci NOT NULL,
  `display_name` varchar(160) COLLATE utf8mb4_unicode_ci NOT NULL,
  `capability` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'TEXT/IMAGE/VIDEO/AUDIO',
  `enabled` tinyint NOT NULL DEFAULT '1',
  `is_default` tinyint NOT NULL DEFAULT '0' COMMENT '1 该能力的默认模型',
  `meta` json DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_model` (`channel_id`,`model_key`,`capability`),
  KEY `idx_model_cap` (`capability`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='渠道下的模型';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `model_entry`
--

LOCK TABLES `model_entry` WRITE;
/*!40000 ALTER TABLE `model_entry` DISABLE KEYS */;
/*!40000 ALTER TABLE `model_entry` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `plugin_registry`
--

DROP TABLE IF EXISTS `plugin_registry`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `plugin_registry` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `plugin_id` varchar(120) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '插件 ID',
  `source` varchar(24) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'builtin' COMMENT 'builtin / package / manual',
  `origin` varchar(24) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'official' COMMENT 'official / custom / thirdParty',
  `name` varchar(160) COLLATE utf8mb4_unicode_ci NOT NULL,
  `version` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '1.0.0',
  `author` varchar(160) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `description` text COLLATE utf8mb4_unicode_ci,
  `manifest` json DEFAULT NULL COMMENT '用户安装插件的完整清单；内置接口从资源加载',
  `config` json DEFAULT NULL COMMENT 'configuration.fields 的填写值',
  `enabled` tinyint NOT NULL DEFAULT '1',
  `load_error` text COLLATE utf8mb4_unicode_ci,
  `installed_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_plugin` (`user_id`,`plugin_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='插件注册表';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `plugin_registry`
--

LOCK TABLES `plugin_registry` WRITE;
/*!40000 ALTER TABLE `plugin_registry` DISABLE KEYS */;
/*!40000 ALTER TABLE `plugin_registry` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `project`
--

DROP TABLE IF EXISTS `project`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `project` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `name` varchar(200) COLLATE utf8mb4_unicode_ci NOT NULL,
  `description` varchar(1000) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `cover_url` varchar(512) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `folder` varchar(128) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT '默认',
  `status` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/ARCHIVED',
  `deleted` tinyint NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `cloud_project_id` bigint DEFAULT NULL COMMENT '云端项目 id（app.cloud-sync 绑定后写入）',
  PRIMARY KEY (`id`),
  KEY `idx_project_user` (`user_id`,`updated_at`),
  KEY `idx_project_cloud` (`cloud_project_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='项目';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `project`
--

LOCK TABLES `project` WRITE;
/*!40000 ALTER TABLE `project` DISABLE KEYS */;
/*!40000 ALTER TABLE `project` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `project_file`
--

DROP TABLE IF EXISTS `project_file`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `project_file` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `project_id` bigint NOT NULL,
  `name` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL,
  `url` varchar(1024) COLLATE utf8mb4_unicode_ci NOT NULL,
  `mime` varchar(128) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `size_bytes` bigint NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_pf_project` (`project_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='项目导入导出文件';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `project_file`
--

LOCK TABLES `project_file` WRITE;
/*!40000 ALTER TABLE `project_file` DISABLE KEYS */;
/*!40000 ALTER TABLE `project_file` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `project_member`
--

DROP TABLE IF EXISTS `project_member`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `project_member` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `project_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `role` varchar(16) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'VIEWER' COMMENT 'OWNER/EDITOR/VIEWER',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_member_project_user` (`project_id`,`user_id`),
  KEY `idx_member_user` (`user_id`),
  KEY `idx_member_project` (`project_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='项目成员';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `project_member`
--

LOCK TABLES `project_member` WRITE;
/*!40000 ALTER TABLE `project_member` DISABLE KEYS */;
/*!40000 ALTER TABLE `project_member` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `refresh_token`
--

DROP TABLE IF EXISTS `refresh_token`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `refresh_token` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `token_hash` char(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `expires_at` datetime NOT NULL,
  `revoked` tinyint NOT NULL DEFAULT '0',
  `user_agent` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `ip` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_rt_hash` (`token_hash`),
  KEY `idx_rt_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='刷新令牌';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `refresh_token`
--

LOCK TABLES `refresh_token` WRITE;
/*!40000 ALTER TABLE `refresh_token` DISABLE KEYS */;
/*!40000 ALTER TABLE `refresh_token` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `skill`
--

DROP TABLE IF EXISTS `skill`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `skill` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `slug` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '稳定标识',
  `name` varchar(128) COLLATE utf8mb4_unicode_ci NOT NULL,
  `summary` varchar(512) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `category` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'GENERAL' COMMENT 'STORYBOARD/INTERVIEW/ASSET/STORY/GENERAL',
  `author` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL DEFAULT 'SoarTV',
  `official` tinyint NOT NULL DEFAULT '1' COMMENT '1 官方 0 用户私有',
  `visibility` tinyint NOT NULL DEFAULT '1' COMMENT '1 市场可见 0 私有',
  `latest_version` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL,
  `required_capabilities` varchar(128) COLLATE utf8mb4_unicode_ci DEFAULT NULL COMMENT 'TEXT,IMAGE,VIDEO,AUDIO 逗号分隔',
  `enabled` tinyint NOT NULL DEFAULT '1',
  `owner_id` bigint DEFAULT NULL COMMENT '私有副本归属用户',
  `install_count` int NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_skill_slug` (`slug`),
  KEY `idx_skill_owner` (`owner_id`)
) ENGINE=InnoDB AUTO_INCREMENT=6 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='技能';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `skill`
--

LOCK TABLES `skill` WRITE;
/*!40000 ALTER TABLE `skill` DISABLE KEYS */;
INSERT INTO `skill` VALUES (1,'two-shot-storyboard','双镜头文字分镜','把一个场景拆成两个镜头，逐镜写清画面、声音与待确认项，适合 8 秒以内的短片开场。','STORYBOARD','SoarTV',1,1,'1.1.0','TEXT',1,NULL,128,'2026-11-26 14:57:13','2026-11-26 14:57:13'),(2,'interview-outline','采访提纲','为一次采访准备三个开放问题、条件追问分支，以及补拍与授权清单。','INTERVIEW','SoarTV',1,1,'1.0.0','TEXT',1,NULL,96,'2026-11-26 14:57:13','2026-11-26 14:57:13'),(3,'asset-checklist','素材清单整理','把一堆散乱素材整理成用途分类、授权记录、时长与声音缺口的可执行清单。','ASSET','SoarTV',1,1,'1.0.0','TEXT',1,NULL,74,'2026-11-26 14:57:13','2026-11-26 14:57:13'),(4,'short-drama-three-act','短剧三幕结构','按钩子—升级—反转把短剧拆成三幕，标注每幕时长、冲突与结尾钩子。','STORY','SoarTV',1,1,'1.0.0','TEXT',1,NULL,152,'2026-11-26 14:57:13','2026-11-26 14:57:13'),(5,'shot-prompt-spec','镜头提示词规范','把一句创意改写成可交给视频模型的结构化提示词：主体、动作、镜头、光线、风格、负面项。','GENERAL','SoarTV',1,1,'1.0.0','TEXT,VIDEO',1,NULL,210,'2026-11-26 14:57:13','2026-11-26 14:57:13');
/*!40000 ALTER TABLE `skill` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `skill_version`
--

DROP TABLE IF EXISTS `skill_version`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `skill_version` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `skill_id` bigint NOT NULL,
  `version` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL,
  `changelog` varchar(512) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `content_md` mediumtext COLLATE utf8mb4_unicode_ci NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_skill_version` (`skill_id`,`version`),
  KEY `idx_version_skill` (`skill_id`)
) ENGINE=InnoDB AUTO_INCREMENT=7 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='技能版本';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `skill_version`
--

LOCK TABLES `skill_version` WRITE;
/*!40000 ALTER TABLE `skill_version` DISABLE KEYS */;
INSERT INTO `skill_version` VALUES (1,1,'1.0.0','首个版本：两镜拆分与画面/声音双栏输出','## 双镜头文字分镜 v1.0\n\n你是一名分镜师。请把一个场景拆成**恰好两个镜头**，每镜不超过 4 秒。\n\n### 输出结构\n1. **镜头一 / 镜头二**：各写景别（远/全/中/近/特）、机位、运镜。\n2. **画面**：主体动作 + 环境细节 + 光源方向，只写摄影机能拍到的东西。\n3. **声音**：环境音、动作音、是否需要旁白；旁白给出逐字稿。\n4. **待确认项**：列出需要创作者拍板的选择（例如道具、服装、时间）。\n\n### 约束\n- 不要写心理描写与比喻，不要用「仿佛」「似乎」。\n- 两个镜头必须有视觉上的因果关系，不能是并列的两张图。\n- 单镜信息量以 3 秒内可读完为准。','2026-11-26 14:57:13'),(2,1,'1.1.0','补充：镜头间必须给出可见的动接动/静接静依据','## 双镜头文字分镜 v1.1\n\n你是一名分镜师。请把一个场景拆成**恰好两个镜头**，每镜不超过 4 秒。\n\n### 输出结构\n1. **镜头一 / 镜头二**：各写景别（远/全/中/近/特）、机位、运镜。\n2. **画面**：主体动作 + 环境细节 + 光源方向，只写摄影机能拍到的东西。\n3. **声音**：环境音、动作音、是否需要旁白；旁白给出逐字稿。\n4. **剪辑依据**：说明两镜之间是动接动、静接静还是动作匹配，剪点落在哪一帧。\n5. **待确认项**：列出需要创作者拍板的选择（例如道具、服装、时间）。\n\n### 约束\n- 不要写心理描写与比喻，不要用「仿佛」「似乎」。\n- 两个镜头必须有视觉上的因果关系，不能是并列的两张图。\n- 单镜信息量以 3 秒内可读完为准。\n- 若两镜无法构成连续性，直接指出并给出替代方案。','2026-11-26 14:57:13'),(3,2,'1.0.0','首个版本：三主问 + 条件追问 + 补拍授权清单','## 采访提纲 v1.0\n\n### 输出结构\n1. **三个开放问题**：每个问题都要求对方讲过程而非结论，禁止是非题。\n2. **条件追问**：给每个主问题准备两条分支——对方答得空泛时怎么逼细节，对方回避时怎么绕回来。\n3. **补拍清单**：采访之外需要补的画面（环境、手部动作、物件特写），各写拍摄条件。\n4. **授权清单**：需要对方书面同意的内容（肖像、声音、场地、第三方素材）。\n\n### 约束\n- 问题一次只问一件事，单句不超过 25 字。\n- 不用「你怎么看」这类空问题。\n- 标注每个问题的预期时长，总时长控制在约定时间内。','2026-11-26 14:57:13'),(4,3,'1.0.0','首个版本：用途/授权/时长/声音缺口四栏','## 素材清单整理 v1.0\n\n### 输出结构（表格）\n| 素材 | 用途 | 授权状态 | 时长/尺寸 | 声音 | 缺口 |\n\n1. **用途**：按片头、主体、转场、结尾归类，一个素材只归一类。\n2. **授权状态**：自有 / 已授权 / 待授权 / 不可用，未知一律标「待授权」。\n3. **声音缺口**：列出需要补录的旁白、环境音、音乐，给出时长需求。\n4. **结论**：先给三句话总结——能用多少、缺什么、最大风险是什么。\n\n### 约束\n- 不要编造素材信息，缺失就写「未提供」。\n- 授权不明的素材不得进入「可用」列。','2026-11-26 14:57:13'),(5,4,'1.0.0','首个版本：三幕配比 + 每幕冲突与钩子','## 短剧三幕结构 v1.0\n\n### 输出结构\n1. **一句话故事**：主角 + 欲望 + 阻碍 + 代价，一句话写完。\n2. **第一幕（0–15%）**：前 3 秒必须出现冲突信号，写明钩子是什么。\n3. **第二幕（15–80%）**：至少两次升级，每次升级都要让主角付出新代价。\n4. **第三幕（80–100%）**：反转必须在前文有伏笔，列出伏笔位置。\n5. **每幕字段**：时长、场景、冲突、角色变化、结尾钩子。\n\n### 约束\n- 不写人物小传，只写能拍出来的动作与台词。\n- 每幕结尾必须留一个未解决的问题。\n- 反转不得依赖巧合或未出现过的信息。','2026-11-26 14:57:13'),(6,5,'1.0.0','首个版本：六段式提示词 + 负面项','## 镜头提示词规范 v1.0\n\n### 输出结构\n1. **主体**：谁/什么，外观特征两个以内，多了会稀释注意力。\n2. **动作**：一个持续动作，写清起止状态。\n3. **镜头**：景别 + 机位 + 运镜（推/拉/摇/移/跟），只选一个运镜。\n4. **光线**：光源方向 + 色温 + 明暗对比。\n5. **风格**：介质与质感（胶片、数字、纪录片），不要堆砌艺术家名。\n6. **负面项**：明确不要出现的东西（水印、文字、多手、畸变）。\n\n### 约束\n- 总长控制在 120 字以内，超出后模型会忽略后段。\n- 不写「高清」「4K」「 masterpiece」这类无效词。\n- 中文提示词里不要混入英文标签，除非模型要求。','2026-11-26 14:57:13');
/*!40000 ALTER TABLE `skill_version` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `sys_role`
--

DROP TABLE IF EXISTS `sys_role`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_role` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `code` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL,
  `name` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `description` varchar(255) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_role_code` (`code`)
) ENGINE=InnoDB AUTO_INCREMENT=3 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='角色';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_role`
--

LOCK TABLES `sys_role` WRITE;
/*!40000 ALTER TABLE `sys_role` DISABLE KEYS */;
INSERT INTO `sys_role` VALUES (1,'ADMIN','管理员','可访问管理后台'),(2,'USER','创作者','默认注册角色');
/*!40000 ALTER TABLE `sys_role` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `sys_user`
--

DROP TABLE IF EXISTS `sys_user`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_user` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `username` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `password_hash` varchar(100) COLLATE utf8mb4_unicode_ci NOT NULL,
  `nickname` varchar(64) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `avatar_url` varchar(512) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `email` varchar(128) COLLATE utf8mb4_unicode_ci DEFAULT NULL,
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '1 正常 0 禁用',
  `deleted` tinyint NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_username` (`username`)
) ENGINE=InnoDB AUTO_INCREMENT=2 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_user`
--

LOCK TABLES `sys_user` WRITE;
/*!40000 ALTER TABLE `sys_user` DISABLE KEYS */;
INSERT INTO `sys_user` VALUES (1,'admin','$2a$10$P8TWvaeyDZha04evICM2ReKFzH2OfFhJMC5xA//7ZZLf97l6FcW6G','管理员',NULL,NULL,1,0,'2026-11-26 14:57:15','2026-11-26 14:57:15');
/*!40000 ALTER TABLE `sys_user` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `sys_user_role`
--

DROP TABLE IF EXISTS `sys_user_role`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_user_role` (
  `user_id` bigint NOT NULL,
  `role_id` bigint NOT NULL,
  PRIMARY KEY (`user_id`,`role_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户角色';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `sys_user_role`
--

LOCK TABLES `sys_user_role` WRITE;
/*!40000 ALTER TABLE `sys_user_role` DISABLE KEYS */;
INSERT INTO `sys_user_role` VALUES (1,1),(1,2);
/*!40000 ALTER TABLE `sys_user_role` ENABLE KEYS */;
UNLOCK TABLES;

--
-- Table structure for table `user_skill`
--

DROP TABLE IF EXISTS `user_skill`;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `user_skill` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `skill_id` bigint NOT NULL,
  `version` varchar(32) COLLATE utf8mb4_unicode_ci NOT NULL,
  `status` tinyint NOT NULL DEFAULT '1' COMMENT '1 启用 0 停用',
  `source_skill_id` bigint DEFAULT NULL COMMENT '由哪个技能复制而来',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_skill` (`user_id`,`skill_id`),
  KEY `idx_user_skill_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='用户已安装技能';
/*!40101 SET character_set_client = @saved_cs_client */;

--
-- Dumping data for table `user_skill`
--

LOCK TABLES `user_skill` WRITE;
/*!40000 ALTER TABLE `user_skill` DISABLE KEYS */;
/*!40000 ALTER TABLE `user_skill` ENABLE KEYS */;
UNLOCK TABLES;
/*!40103 SET TIME_ZONE=@OLD_TIME_ZONE */;

/*!40101 SET SQL_MODE=@OLD_SQL_MODE */;
/*!40014 SET FOREIGN_KEY_CHECKS=@OLD_FOREIGN_KEY_CHECKS */;
/*!40014 SET UNIQUE_CHECKS=@OLD_UNIQUE_CHECKS */;
/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;
/*!40101 SET CHARACTER_SET_RESULTS=@OLD_CHARACTER_SET_RESULTS */;
/*!40101 SET COLLATION_CONNECTION=@OLD_COLLATION_CONNECTION */;
/*!40111 SET SQL_NOTES=@OLD_SQL_NOTES */;

-- Dump completed on 2026-11-26 14:57:51
