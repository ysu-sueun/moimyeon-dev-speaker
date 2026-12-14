// Direct MySQL reads for the DB layer of every verdict. Independent of the backend: it checks what was persisted.
import fs from 'node:fs';
import mysql from 'mysql2/promise';
import { LEDGER_FILE } from './config.mjs';

export class Db {
  constructor(config) {
    this.pool = mysql.createPool({ host: config.dbHost, port: config.dbPort, user: config.dbUser,
      password: config.dbPassword, database: config.dbName, connectionLimit: 3, timezone: '+09:00', dateStrings: true });
  }
  async rows(sql, params = []) { const [rows] = await this.pool.query(sql, params); return rows; }
  async one(sql, params = []) { return (await this.rows(sql, params))[0] ?? null; }
  async value(sql, params = []) { const row = await this.one(sql, params); return row ? Object.values(row)[0] : null; }
  close() { return this.pool.end(); }

  userByEmail(email) { return this.one('SELECT id,email,name,role,password_hash FROM users WHERE email=?', [email.toLowerCase()]); }
  async userId(email) { return (await this.userByEmail(email))?.id ?? null; }

  /** Recruitment, course and candidate rows of one class, with candidate labels for readable comparisons. */
  async course(courseId) {
    const head = await this.one(`SELECT c.id,c.title,c.status course_status,c.address_detail,r.phase,r.flow_version,r.closes_at,r.decided_at
      FROM courses c LEFT JOIN ranked_recruitments r ON r.course_id=c.id WHERE c.id=?`, [courseId]);
    const slots = await this.rows(`SELECT s.id,k.label,s.status,s.active_count,k.minimum,k.capacity,n.reason
      FROM course_slots s JOIN ranked_candidates k ON k.slot_id=s.id LEFT JOIN ranked_decision_notes n ON n.slot_id=s.id
      WHERE s.course_id=? ORDER BY s.id`, [courseId]);
    return head && { ...head, slots };
  }
  async labels(courseId) {
    const map = new Map();
    for (const s of (await this.course(courseId))?.slots ?? []) { map.set(s.label, s.id); map.set(s.id, s.label); }
    return map;
  }
  /** One student's persisted state in one class. Every field is what the tables actually hold. */
  async student(courseId, email) {
    const userId = await this.userId(email);
    const app = await this.one(`SELECT a.id,a.state,a.assigned_slot_id,k.label slot_label,a.allow_move,a.receive_proposals,p.state payment_state
      FROM ranked_applications a LEFT JOIN ranked_candidates k ON k.slot_id=a.assigned_slot_id
      LEFT JOIN ranked_payments p ON p.application_id=a.id WHERE a.course_id=? AND a.user_id=?`, [courseId, userId]);
    const checkouts = await this.rows(`SELECT id,state,attempts,amount,application_id,last_error FROM gateway_checkouts
      WHERE course_id=? AND user_id=? ORDER BY created_at DESC,id DESC`, [courseId, userId]);
    const offers = app ? await this.rows(`SELECT o.id,o.state,o.expires_at,k.label target FROM ranked_offers o
      JOIN ranked_candidates k ON k.slot_id=o.target_slot_id WHERE o.application_id=? ORDER BY o.id`, [app.id]) : [];
    const preferences = app ? await this.rows(`SELECT p.id,k.label,p.preference_rank,p.auto_confirm,p.withdrawn FROM ranked_preferences p
      JOIN ranked_candidates k ON k.slot_id=p.slot_id WHERE p.application_id=? ORDER BY p.preference_rank`, [app.id]) : [];
    const events = app ? await this.rows(`SELECT e.id,f.label from_label,t.label to_label,e.occurred_at FROM ranked_assignment_events e
      LEFT JOIN ranked_candidates f ON f.slot_id=e.from_slot_id LEFT JOIN ranked_candidates t ON t.slot_id=e.to_slot_id
      WHERE e.application_id=? ORDER BY e.id`, [app.id]) : [];
    return { userId, app, checkouts, offers, pendingOffers: offers.filter(o => o.state === 'PENDING'), preferences, events };
  }
  /** Same safety invariants the W01-W12 harness asserts after every step. */
  async invariants(courseId) {
    const overCapacity = await this.value(`SELECT COUNT(*) FROM course_slots s JOIN ranked_candidates c ON c.slot_id=s.id
      WHERE s.course_id=? AND (SELECT COUNT(*) FROM ranked_applications a WHERE a.assigned_slot_id=s.id)
        +(SELECT COUNT(*) FROM ranked_offers o WHERE o.target_slot_id=s.id AND o.state='PENDING')>c.capacity`, [courseId]);
    const unfunded = await this.value(`SELECT COUNT(*) FROM ranked_applications a JOIN ranked_payments p ON p.application_id=a.id
      WHERE a.course_id=? AND a.assigned_slot_id IS NOT NULL AND p.state<>'ALLOCATED'`, [courseId]);
    return { overCapacity: Number(overCapacity), unfunded: Number(unfunded) };
  }
}

/** The E2E mock PG ledger file (e2e/.data/mock-pg/payments.json) as the PG itself recorded it. */
export function ledger() {
  if (!fs.existsSync(LEDGER_FILE)) return {};
  return JSON.parse(fs.readFileSync(LEDGER_FILE, 'utf8'));
}
