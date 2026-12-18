-- =============================================================
--  增量升级：预约锁定 + 候补队列（2026-12-18）
--  语义：借用申请「批准后才锁定」该教室+日期+大节；
--        已被锁定时新申请自动进入候补队列，锁定释放后按排队顺序
--        把第 1 位候补转为「待审批」申请（需管理员再审批）。
--  可重复执行：建表 IF NOT EXISTS，过程/触发器先 DROP 再建。
--  执行：mysql --default-character-set=utf8mb4 -uroot -p < upgrade_20261218_reservation_lock.sql
-- =============================================================

USE ks;
SET NAMES utf8mb4;

-- ---------------- 1. 预约锁定表：一个时段只能有一条生效锁定 ----------------
CREATE TABLE IF NOT EXISTS room_lock (
    lock_id   INT AUTO_INCREMENT PRIMARY KEY,
    room_id   INT NOT NULL,
    slot_id   INT NOT NULL,
    lock_date DATE NOT NULL,
    borrow_id INT NOT NULL COMMENT '对应的已批准借用记录',
    locked_at DATETIME DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_room_lock (room_id, slot_id, lock_date),
    UNIQUE KEY uk_room_lock_borrow (borrow_id),
    CONSTRAINT fk_lock_room   FOREIGN KEY (room_id)   REFERENCES room (room_id) ON DELETE CASCADE,
    CONSTRAINT fk_lock_slot   FOREIGN KEY (slot_id)   REFERENCES time_slot (slot_id),
    CONSTRAINT fk_lock_borrow FOREIGN KEY (borrow_id) REFERENCES borrow (borrow_id) ON DELETE CASCADE
) ENGINE = InnoDB COMMENT '教室预约锁定（批准后生成）';

-- ---------------- 2. 候补队列表 ----------------
CREATE TABLE IF NOT EXISTS borrow_waitlist (
    wait_id     INT AUTO_INCREMENT PRIMARY KEY,
    room_id     INT NOT NULL,
    slot_id     INT NOT NULL,
    borrow_date DATE NOT NULL,
    teacher_id  INT NOT NULL,
    purpose     VARCHAR(100),
    status      VARCHAR(10) DEFAULT '候补中' COMMENT '候补中/已转正/已取消',
    queue_time  DATETIME DEFAULT CURRENT_TIMESTAMP COMMENT '排队时间，先到先得',
    promoted_at DATETIME NULL COMMENT '转正时间',
    borrow_id   INT NULL COMMENT '转正后生成的待审批借用记录',
    KEY idx_wait_slot (room_id, slot_id, borrow_date, status, queue_time),
    KEY idx_wait_teacher (teacher_id),
    CONSTRAINT fk_wait_room    FOREIGN KEY (room_id)    REFERENCES room (room_id) ON DELETE CASCADE,
    CONSTRAINT fk_wait_slot    FOREIGN KEY (slot_id)    REFERENCES time_slot (slot_id),
    CONSTRAINT fk_wait_teacher FOREIGN KEY (teacher_id) REFERENCES teacher (teacher_id) ON DELETE CASCADE,
    CONSTRAINT fk_wait_borrow  FOREIGN KEY (borrow_id)  REFERENCES borrow (borrow_id) ON DELETE SET NULL
) ENGINE = InnoDB COMMENT '教室预约候补队列';

-- ---------------- 3. 辅助过程：按顺序递补候补队列 ----------------
DROP PROCEDURE IF EXISTS sp_promote_waitlist;
DELIMITER $$
CREATE PROCEDURE sp_promote_waitlist(
    IN  p_room_id INT,
    IN  p_slot_id INT,
    IN  p_date    DATE,
    OUT p_msg     VARCHAR(200)
)
BEGIN
    DECLARE v_wait_id  INT DEFAULT NULL;
    DECLARE v_teacher  INT;
    DECLARE v_purpose  VARCHAR(100);
    DECLARE v_new_id   INT;
    DECLARE v_tname    VARCHAR(50);

    SET p_msg = NULL;

    -- 该时段仍被锁定时不递补
    IF NOT EXISTS (SELECT 1 FROM room_lock
                    WHERE room_id = p_room_id AND slot_id = p_slot_id AND lock_date = p_date) THEN
        SELECT wait_id, teacher_id, purpose
          INTO v_wait_id, v_teacher, v_purpose
          FROM borrow_waitlist
         WHERE room_id = p_room_id AND slot_id = p_slot_id
           AND borrow_date = p_date AND status = '候补中'
         ORDER BY queue_time, wait_id
         LIMIT 1
           FOR UPDATE;

        IF v_wait_id IS NOT NULL THEN
            INSERT INTO borrow(room_id, slot_id, teacher_id, borrow_date, purpose, status)
            VALUES (p_room_id, p_slot_id, v_teacher, p_date, v_purpose, '待审批');
            SET v_new_id = LAST_INSERT_ID();

            UPDATE borrow_waitlist
               SET status = '已转正', promoted_at = NOW(), borrow_id = v_new_id
             WHERE wait_id = v_wait_id;

            SELECT name INTO v_tname FROM teacher WHERE teacher_id = v_teacher;
            SET p_msg = CONCAT('候补第 1 位「', COALESCE(v_tname, '未知教师'),
                               '」已按顺序转为待审批申请');
        END IF;
    END IF;
END$$
DELIMITER ;

-- ---------------- 4. 存储过程：审批借用（通过即锁定 / 驳回释放队列） ----------------
DROP PROCEDURE IF EXISTS sp_audit_borrow;
DELIMITER $$
CREATE PROCEDURE sp_audit_borrow(
    IN  p_borrow_id INT,
    IN  p_action    VARCHAR(10),
    IN  p_approver  VARCHAR(50),
    OUT p_result    VARCHAR(255)
)
BEGIN
    DECLARE v_status VARCHAR(10) DEFAULT NULL;
    DECLARE v_room   INT;
    DECLARE v_slot   INT;
    DECLARE v_date   DATE;
    DECLARE v_err    VARCHAR(128) DEFAULT '';
    DECLARE v_promo  VARCHAR(200) DEFAULT NULL;

    -- SIGNAL SQLSTATE '45000' 的默认错误码是 1644，必须按 SQLSTATE 捕获
    DECLARE EXIT HANDLER FOR SQLSTATE '45000'
    BEGIN
        GET DIAGNOSTICS CONDITION 1 v_err = MESSAGE_TEXT;
        ROLLBACK;
        SET p_result = CONCAT('失败：', v_err);
    END;
    -- 唯一键冲突：并发审批时被 uk_room_lock 拦下
    DECLARE EXIT HANDLER FOR 1062
    BEGIN
        ROLLBACK;
        SET p_result = '失败：该教室该时段已被锁定（已有已批准预约），不能重复批准';
    END;
    DECLARE EXIT HANDLER FOR SQLEXCEPTION
    BEGIN
        ROLLBACK;
        SET p_result = '失败：数据库执行异常，审批未生效';
    END;

    START TRANSACTION;

    SELECT status, room_id, slot_id, borrow_date
      INTO v_status, v_room, v_slot, v_date
      FROM borrow WHERE borrow_id = p_borrow_id
       FOR UPDATE;

    IF v_status IS NULL THEN
        ROLLBACK;
        SET p_result = '失败：借用记录不存在';
    ELSEIF v_status <> '待审批' THEN
        ROLLBACK;
        SET p_result = CONCAT('失败：当前状态为「', v_status, '」，只有待审批记录可审批');
    ELSEIF p_action NOT IN ('通过', '驳回') THEN
        ROLLBACK;
        SET p_result = '失败：审批动作只能是「通过」或「驳回」';
    ELSEIF p_action = '通过' THEN
        -- 触发器先复核教室维修与重复批准，再写入锁定记录（唯一键兜底）
        UPDATE borrow
           SET status = '已批准', approver = COALESCE(NULLIF(p_approver, ''), 'system')
         WHERE borrow_id = p_borrow_id;
        INSERT INTO room_lock(room_id, slot_id, lock_date, borrow_id)
        VALUES (v_room, v_slot, v_date, p_borrow_id);
        COMMIT;
        SET p_result = '成功：已批准并锁定该教室该时段';
    ELSE
        UPDATE borrow
           SET status = '已驳回', approver = COALESCE(NULLIF(p_approver, ''), 'system')
         WHERE borrow_id = p_borrow_id;
        CALL sp_promote_waitlist(v_room, v_slot, v_date, v_promo);
        COMMIT;
        SET p_result = CONCAT('成功：已驳回', IFNULL(CONCAT('；', v_promo), ''));
    END IF;
END$$
DELIMITER ;

-- ---------------- 5. 存储过程：取消借用（释放锁定并递补候补） ----------------
DROP PROCEDURE IF EXISTS sp_cancel_borrow;
DELIMITER $$
CREATE PROCEDURE sp_cancel_borrow(
    IN  p_borrow_id INT,
    IN  p_operator  VARCHAR(50),
    OUT p_result    VARCHAR(255)
)
BEGIN
    DECLARE v_status VARCHAR(10) DEFAULT NULL;
    DECLARE v_room   INT;
    DECLARE v_slot   INT;
    DECLARE v_date   DATE;
    DECLARE v_promo  VARCHAR(200) DEFAULT NULL;

    DECLARE EXIT HANDLER FOR SQLEXCEPTION
    BEGIN
        ROLLBACK;
        SET p_result = '失败：数据库执行异常，取消未生效';
    END;

    START TRANSACTION;

    SELECT status, room_id, slot_id, borrow_date
      INTO v_status, v_room, v_slot, v_date
      FROM borrow WHERE borrow_id = p_borrow_id
       FOR UPDATE;

    IF v_status IS NULL THEN
        ROLLBACK;
        SET p_result = '失败：借用记录不存在';
    ELSEIF v_status NOT IN ('待审批', '已批准') THEN
        ROLLBACK;
        SET p_result = CONCAT('失败：当前状态为「', v_status, '」，不能取消');
    ELSE
        UPDATE borrow
           SET status = '已取消',
               approver = COALESCE(approver, COALESCE(NULLIF(p_operator, ''), 'system'))
         WHERE borrow_id = p_borrow_id;

        IF v_status = '已批准' THEN
            DELETE FROM room_lock WHERE borrow_id = p_borrow_id;
        END IF;

        -- 已批准取消后释放了锁定；待审批取消后若时段本就空闲，也顺延候补
        CALL sp_promote_waitlist(v_room, v_slot, v_date, v_promo);
        COMMIT;
        SET p_result = CONCAT(
            IF(v_status = '已批准', '成功：已取消并释放锁定', '成功：已取消'),
            IFNULL(CONCAT('；', v_promo), '')
        );
    END IF;
END$$
DELIMITER ;

-- ---------------- 6. 触发器：改为已批准前复核维修与重复批准 ----------------
DROP TRIGGER IF EXISTS trg_borrow_before_update;
DELIMITER $$
CREATE TRIGGER trg_borrow_before_update
BEFORE UPDATE ON borrow FOR EACH ROW
BEGIN
    IF NEW.status = '已批准' AND OLD.status <> '已批准' THEN
        IF (SELECT status FROM room WHERE room_id = NEW.room_id) = '维修' THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '教室维修中，不能批准预约';
        END IF;
        IF EXISTS (SELECT 1 FROM borrow
                   WHERE room_id = NEW.room_id AND slot_id = NEW.slot_id
                     AND borrow_date = NEW.borrow_date AND status = '已批准'
                     AND borrow_id <> NEW.borrow_id) THEN
            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '该教室该时段已有已批准的预约（已锁定），不能重复批准';
        END IF;
        IF NEW.approver IS NULL OR NEW.approver = '' THEN
            SET NEW.approver = 'system';
        END IF;
    END IF;
END$$
DELIMITER ;

-- ---------------- 7. 回填：为存量已批准借用补建锁定记录 ----------------
INSERT IGNORE INTO room_lock(room_id, slot_id, lock_date, borrow_id)
SELECT b.room_id, b.slot_id, b.borrow_date, b.borrow_id
  FROM borrow b
 WHERE b.status = '已批准';
