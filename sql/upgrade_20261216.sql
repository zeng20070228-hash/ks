-- =============================================================
--  ks 库对象升级脚本（索引 / 函数 / 触发器 / 存储过程 / 事件 / 账号）
--  适用：已按旧版 init.sql 建好的 ks 库，补建第五章要求的"存储器等对象"
--  执行：mysql --default-character-set=utf8mb4 -uroot -p < upgrade_20261216.sql
--  说明：脚本幂等，可重复执行；不修改任何业务数据
-- =============================================================

USE ks;
SET NAMES utf8mb4;

-- -------------------------------------------------------------
-- 1. 辅助索引
--    idx_borrow_room_date : 审批冲突检查 / 按日期看占用
--    idx_schedule_slot_week: 空闲教室查询（按时间段 + 周次区间筛选）
-- -------------------------------------------------------------
DROP PROCEDURE IF EXISTS __add_index;
DELIMITER $$
CREATE PROCEDURE __add_index(IN p_table VARCHAR(64), IN p_index VARCHAR(64), IN p_cols VARCHAR(255))
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.STATISTICS
                   WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = p_table AND INDEX_NAME = p_index) THEN
        SET @ddl = CONCAT('ALTER TABLE `', p_table, '` ADD INDEX `', p_index, '` (', p_cols, ')');
        PREPARE stmt FROM @ddl;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END$$
DELIMITER ;

CALL __add_index('borrow',   'idx_borrow_room_date',    'room_id, slot_id, borrow_date, status');
CALL __add_index('schedule', 'idx_schedule_slot_week',  'slot_id, start_week, end_week');
DROP PROCEDURE __add_index;

-- -------------------------------------------------------------
-- 2. 标量函数：查询某间教室的利用率（%）
-- -------------------------------------------------------------
DROP FUNCTION IF EXISTS fn_room_usage_rate;
DELIMITER $$
CREATE FUNCTION fn_room_usage_rate(p_room_id INT) RETURNS DECIMAL(5,1)
READS SQL DATA
BEGIN
    DECLARE v_rate DECIMAL(5,1) DEFAULT 0.0;
    SELECT COALESCE(usage_rate, 0) INTO v_rate FROM v_room_usage WHERE room_id = p_room_id;
    RETURN v_rate;
END$$
DELIMITER ;

-- -------------------------------------------------------------
-- 3. 触发器：借用记录被改为"已批准"之前做最后一道校验
--    （应用层校验之外，在数据库层兜底：维修教室不可批、同日同时段不可重复占用）
-- -------------------------------------------------------------
DROP TRIGGER IF EXISTS trg_borrow_before_update;
DELIMITER $$
CREATE TRIGGER trg_borrow_before_update
BEFORE UPDATE ON borrow FOR EACH ROW
BEGIN
    IF NEW.status = '已批准' AND OLD.status <> '已批准' THEN
        IF (SELECT status FROM room WHERE room_id = NEW.room_id) = '维修' THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '教室维修中，不能批准借用';
        END IF;
        IF EXISTS (SELECT 1 FROM borrow
                   WHERE room_id = NEW.room_id AND slot_id = NEW.slot_id
                     AND borrow_date = NEW.borrow_date AND status = '已批准'
                     AND borrow_id <> NEW.borrow_id) THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '该教室该时段已有已批准的借用，不能重复批准';
        END IF;
        IF NEW.approver IS NULL OR NEW.approver = '' THEN
            SET NEW.approver = 'system';
        END IF;
    END IF;
END$$
DELIMITER ;

-- -------------------------------------------------------------
-- 4. 存储过程：审批借用（通过 / 驳回），带状态机与异常处理
--    出参 p_result 形如 "成功：已批准" / "失败：……"
-- -------------------------------------------------------------
DROP PROCEDURE IF EXISTS sp_audit_borrow;
DELIMITER $$
CREATE PROCEDURE sp_audit_borrow(
    IN  p_borrow_id INT,
    IN  p_action    VARCHAR(10),
    IN  p_approver  VARCHAR(50),
    OUT p_result    VARCHAR(100)
)
BEGIN
    DECLARE v_status VARCHAR(10) DEFAULT NULL;
    DECLARE v_err    VARCHAR(128) DEFAULT '';
    -- SIGNAL SQLSTATE '45000' 的默认错误码是 1644，必须按 SQLSTATE 捕获
    DECLARE EXIT HANDLER FOR SQLSTATE '45000'
    BEGIN
        GET DIAGNOSTICS CONDITION 1 v_err = MESSAGE_TEXT;
        SET p_result = CONCAT('失败：', v_err);
    END;

    SELECT status INTO v_status FROM borrow WHERE borrow_id = p_borrow_id;
    IF v_status IS NULL THEN
        SET p_result = '失败：借用记录不存在';
    ELSEIF v_status <> '待审批' THEN
        SET p_result = CONCAT('失败：当前状态为「', v_status, '」，只有待审批记录可审批');
    ELSEIF p_action NOT IN ('通过', '驳回') THEN
        SET p_result = '失败：审批动作只能是「通过」或「驳回」';
    ELSE
        IF p_action = '通过' THEN
            UPDATE borrow SET status = '已批准', approver = COALESCE(NULLIF(p_approver, ''), 'system')
             WHERE borrow_id = p_borrow_id;
            SET p_result = '成功：已批准';
        ELSE
            UPDATE borrow SET status = '已驳回', approver = COALESCE(NULLIF(p_approver, ''), 'system')
             WHERE borrow_id = p_borrow_id;
            SET p_result = '成功：已驳回';
        END IF;
    END IF;
END$$
DELIMITER ;

-- -------------------------------------------------------------
-- 5. 存储过程：空闲教室查询（指定星期、大节、周次区间、单双周、最小容量）
--    判定 = 状态可用 且 容量达标 且 该时间段在周次区间内不存在冲突排课
-- -------------------------------------------------------------
DROP PROCEDURE IF EXISTS sp_free_rooms;
DELIMITER $$
CREATE PROCEDURE sp_free_rooms(
    IN p_day          TINYINT,
    IN p_section      TINYINT,
    IN p_start_week   TINYINT,
    IN p_end_week     TINYINT,
    IN p_week_type    VARCHAR(4),
    IN p_min_capacity INT
)
BEGIN
    SELECT r.room_id, r.room_no, r.building, r.floor, r.capacity, r.room_type,
           (SELECT GROUP_CONCAT(e.name ORDER BY e.equip_id SEPARATOR '、')
              FROM room_equipment re JOIN equipment e ON e.equip_id = re.equip_id
             WHERE re.room_id = r.room_id) AS equipments
      FROM room r
      JOIN time_slot ts ON ts.day_of_week = p_day AND ts.section_no = p_section
     WHERE r.status = '可用'
       AND r.capacity >= p_min_capacity
       AND NOT EXISTS (
             SELECT 1 FROM schedule s
              WHERE s.room_id = r.room_id AND s.slot_id = ts.slot_id
                AND s.start_week <= p_end_week AND s.end_week >= p_start_week
                AND (s.week_type = '全' OR p_week_type = '全' OR s.week_type = p_week_type)
           )
     ORDER BY r.building, r.room_no;
END$$
DELIMITER ;

-- -------------------------------------------------------------
-- 6. 事件：每周日凌晨 3 点清理 30 天前已结束的驳回/取消借用记录
-- -------------------------------------------------------------
DROP EVENT IF EXISTS ev_purge_expired_borrow;
CREATE EVENT ev_purge_expired_borrow
ON SCHEDULE EVERY 1 WEEK STARTS '2026-12-20 03:00:00'
ON COMPLETION PRESERVE ENABLE
COMMENT '清理 30 天前已结束的驳回/取消借用记录'
DO
  DELETE FROM borrow
   WHERE status IN ('已驳回', '已取消')
     AND borrow_date < CURDATE() - INTERVAL 30 DAY;

-- -------------------------------------------------------------
-- 7. 账号与权限（最小权限原则）
--    ks_app：应用账号，只授 ks 库的增删改查 + 执行存储过程/函数
--    ks_ro ：只读账号，报表/手工查询使用
-- -------------------------------------------------------------
CREATE USER IF NOT EXISTS 'ks_app'@'localhost' IDENTIFIED BY 'Ks_app@2026';
CREATE USER IF NOT EXISTS 'ks_app'@'127.0.0.1' IDENTIFIED BY 'Ks_app@2026';
ALTER USER 'ks_app'@'localhost' IDENTIFIED BY 'Ks_app@2026';
ALTER USER 'ks_app'@'127.0.0.1' IDENTIFIED BY 'Ks_app@2026';
GRANT SELECT, INSERT, UPDATE, DELETE, EXECUTE ON ks.* TO 'ks_app'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE, EXECUTE ON ks.* TO 'ks_app'@'127.0.0.1';

CREATE USER IF NOT EXISTS 'ks_ro'@'localhost' IDENTIFIED BY 'Ks_ro@2026';
CREATE USER IF NOT EXISTS 'ks_ro'@'127.0.0.1' IDENTIFIED BY 'Ks_ro@2026';
ALTER USER 'ks_ro'@'localhost' IDENTIFIED BY 'Ks_ro@2026';
ALTER USER 'ks_ro'@'127.0.0.1' IDENTIFIED BY 'Ks_ro@2026';
GRANT SELECT ON ks.* TO 'ks_ro'@'localhost';
GRANT SELECT ON ks.* TO 'ks_ro'@'127.0.0.1';

FLUSH PRIVILEGES;
