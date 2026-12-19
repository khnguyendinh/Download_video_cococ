import { Component, OnDestroy } from '@angular/core';
import { NzMessageService } from 'ng-zorro-antd/message';
import { ApiService, JoinJob } from '../../_shared/services/api.service';

interface JoinFile {
  path: string;
  name: string;
  /** Thời điểm đọc được từ tên file (ms, hoặc số giây trong ngày nếu tên chỉ có giờ), null = không đọc được */
  time: number | null;
  /** Thời gian hiển thị, vd "02/12/2024 15:30:45" */
  timeLabel: string;
}

@Component({
  selector: 'app-join',
  templateUrl: './join.component.html',
  styleUrls: ['../upload/upload.component.scss', '../convert/convert.component.scss', './join.component.scss'],
})
export class JoinComponent implements OnDestroy {

  readonly Math = Math;

  files: JoinFile[] = [];
  reencode = false;
  outputName = '';

  state: 'idle' | 'running' | 'done' = 'idle';
  job?: JoinJob;
  starting = false;

  private pollTimer?: ReturnType<typeof setInterval>;

  constructor(private api: ApiService, private message: NzMessageService) {}

  ngOnDestroy(): void {
    this.stopPolling();
  }

  // ─── Chọn file + sắp xếp ────────────────────────────

  pickVideos(): void {
    this.api.pickFiles('video').subscribe({
      next: (res) => {
        const added = res.files.filter((f) => !this.files.some((x) => x.path === f));
        this.files = [...this.files, ...added.map((p) => this.toJoinFile(p))];
        this.sortByTime();
        if (added.length) this.message.success(`Đã thêm ${added.length} video`);
      },
      error: (err) => this.message.error(err?.error?.error || 'Không mở được hộp thoại chọn file'),
    });
  }

  /** File có thời gian xếp theo thời gian tăng dần; file không đọc được thời gian xếp cuối theo tên. */
  sortByTime(): void {
    const byName = (a: JoinFile, b: JoinFile) =>
      a.name.localeCompare(b.name, undefined, { numeric: true, sensitivity: 'base' });
    this.files = [...this.files].sort((a, b) => {
      if (a.time !== null && b.time !== null) return a.time - b.time || byName(a, b);
      if (a.time !== null) return -1;
      if (b.time !== null) return 1;
      return byName(a, b);
    });
  }

  move(i: number, delta: number): void {
    const j = i + delta;
    if (j < 0 || j >= this.files.length) return;
    const arr = [...this.files];
    [arr[i], arr[j]] = [arr[j], arr[i]];
    this.files = arr;
  }

  remove(i: number): void {
    this.files = this.files.filter((_, idx) => idx !== i);
  }

  clear(): void {
    this.files = [];
  }

  get noTimeCount(): number {
    return this.files.filter((f) => f.time === null).length;
  }

  get canStart(): boolean {
    return this.files.length >= 2 && !this.starting;
  }

  folderOf(path: string): string {
    const i = Math.max(path.lastIndexOf('\\'), path.lastIndexOf('/'));
    return i > 0 ? path.substring(0, i) : path;
  }

  ext(path: string): string {
    return (path.split('.').pop() || '').toUpperCase();
  }

  private toJoinFile(path: string): JoinFile {
    const name = path.split(/[\\/]/).pop() || path;
    const parsed = parseTimeFromName(name);
    return { path, name, time: parsed?.time ?? null, timeLabel: parsed?.label ?? '' };
  }

  // ─── Ghép ───────────────────────────────────────────

  start(): void {
    if (!this.canStart) return;
    this.starting = true;
    this.api.startJoin({
      paths: this.files.map((f) => f.path),
      mode: this.reencode ? 'REENCODE' : 'COPY',
      outputName: this.outputName.trim() || undefined,
    }).subscribe({
      next: (job) => {
        this.starting = false;
        this.job = job;
        this.state = 'running';
        this.startPolling();
      },
      error: (err) => {
        this.starting = false;
        this.message.error(err?.error?.error || 'Không bắt đầu ghép được');
      },
    });
  }

  cancel(): void {
    if (this.job) this.api.cancelJoin(this.job.id).subscribe();
  }

  /** Quay lại màn chọn file, giữ danh sách để thử lại (vd đổi sang Encode lại). */
  back(): void {
    this.stopPolling();
    this.job = undefined;
    this.state = 'idle';
  }

  reset(): void {
    this.back();
    this.files = [];
    this.outputName = '';
  }

  private startPolling(): void {
    this.stopPolling();
    this.pollTimer = setInterval(() => {
      if (!this.job) return;
      this.api.getJoinStatus(this.job.id).subscribe({
        next: (job) => {
          this.job = job;
          if (job.status !== 'RUNNING') {
            this.state = 'done';
            this.stopPolling();
            if (job.status === 'DONE') this.message.success('🎉 Ghép video xong!');
            else if (job.status === 'CANCELLED') this.message.warning('Đã huỷ ghép video');
            else this.message.error('Ghép video lỗi');
          }
        },
        error: () => {},
      });
    }, 700);
  }

  private stopPolling(): void {
    if (this.pollTimer) clearInterval(this.pollTimer);
    this.pollTimer = undefined;
  }

  formatDuration(sec: number): string {
    if (!sec) return '';
    const s = Math.round(sec);
    const h = Math.floor(s / 3600);
    const m = Math.floor((s % 3600) / 60);
    const ss = String(s % 60).padStart(2, '0');
    return h ? `${h}:${String(m).padStart(2, '0')}:${ss}` : `${m}:${ss}`;
  }
}

// ─── Đọc thời gian trong tên file ─────────────────────────

const pad = (n: number) => String(n).padStart(2, '0');

function validDateTime(y: number, mo: number, d: number, h = 0, mi = 0, s = 0): boolean {
  return y >= 1990 && y <= 2100 && mo >= 1 && mo <= 12 && d >= 1 && d <= 31
    && h < 24 && mi < 60 && s < 60;
}

function dateResult(y: number, mo: number, d: number, h?: number, mi?: number, s?: number) {
  const hasTime = h !== undefined && mi !== undefined;
  const time = new Date(y, mo - 1, d, h ?? 0, mi ?? 0, s ?? 0).getTime();
  const label = `${pad(d)}/${pad(mo)}/${y}` + (hasTime ? ` ${pad(h!)}:${pad(mi!)}` + (s !== undefined ? `:${pad(s)}` : '') : '');
  return { time, label };
}

const num = (v?: string) => (v === undefined ? undefined : Number(v));

/**
 * Hỗ trợ các kiểu tên thường gặp:
 *   20241202_153045, VID_20241202_153045, 2024-12-02 15-30-45 (OBS), 2024.12.02_15.30.45,
 *   02-12-2024 15h30, 1733128245 / 1733128245123 (unix time), 15h30 / 15-30-45 (chỉ có giờ).
 */
export function parseTimeFromName(fileName: string): { time: number; label: string } | null {
  const name = fileName.replace(/\.[^.]+$/, '');

  // yyyy mm dd [hh mm [ss]]
  const a = /(?<!\d)(\d{4})[-_.]?(\d{2})[-_.]?(\d{2})(?:[ _T.\-]*(?:at[ _]+)?(\d{2})[-_.:h]?(\d{2})(?:[-_.:m]?(\d{2}))?)?/.exec(name);
  if (a) {
    const [y, mo, d, h, mi, s] = [num(a[1])!, num(a[2])!, num(a[3])!, num(a[4]), num(a[5]), num(a[6])];
    if (validDateTime(y, mo, d, h, mi, s)) return dateResult(y, mo, d, h, mi, s);
    if (validDateTime(y, mo, d)) return dateResult(y, mo, d);
  }

  // dd mm yyyy [hh mm [ss]]
  const b = /(?<!\d)(\d{1,2})[-_.](\d{1,2})[-_.](\d{4})(?:[ _T.\-]+(\d{1,2})[-_.:h](\d{2})(?:[-_.:m](\d{2}))?)?/.exec(name);
  if (b) {
    const [d, mo, y, h, mi, s] = [num(b[1])!, num(b[2])!, num(b[3])!, num(b[4]), num(b[5]), num(b[6])];
    if (validDateTime(y, mo, d, h, mi, s)) return dateResult(y, mo, d, h, mi, s);
    if (validDateTime(y, mo, d)) return dateResult(y, mo, d);
  }

  // Unix time (giây hoặc mili giây)
  const u = /(?<!\d)(1[5-9]\d{8}(?:\d{3})?)(?!\d)/.exec(name);
  if (u) {
    const ms = u[1].length === 13 ? Number(u[1]) : Number(u[1]) * 1000;
    const dt = new Date(ms);
    return dateResult(dt.getFullYear(), dt.getMonth() + 1, dt.getDate(), dt.getHours(), dt.getMinutes(), dt.getSeconds());
  }

  // Chỉ có giờ: hh:mm[:ss], 15h30, 15h30m20, 15-30-45
  const c = /(?<!\d)(\d{1,2})[h:.\-_](\d{2})(?:[m:.\-_](\d{2}))?(?!\d)/.exec(name);
  if (c) {
    const [h, mi, s] = [Number(c[1]), Number(c[2]), num(c[3])];
    if (h < 24 && mi < 60 && (s === undefined || s < 60)) {
      return {
        time: h * 3600 + mi * 60 + (s ?? 0),
        label: `${pad(h)}:${pad(mi)}` + (s !== undefined ? `:${pad(s)}` : ''),
      };
    }
  }
  return null;
}
