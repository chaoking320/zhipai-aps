import React, { useMemo, useRef, useState } from 'react';
import { Button, Popover, Radio, Slider, Space, Tag, Tooltip, message } from 'antd';
import {
  ExclamationCircleOutlined,
  LockOutlined,
  ThunderboltOutlined,
  ToolOutlined,
  UndoOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import dayjs from 'dayjs';
import type {
  ResourceLoadItem,
  SandboxEngineResult,
  SandboxResource,
  SandboxTaskResult,
} from '../../../api/apsSandbox';

interface SandboxGanttProps {
  baseStartTime: string;
  resources: SandboxResource[];
  engineResult: SandboxEngineResult;
  onToggleDowntime: (resourceId: string) => void;
  loading?: boolean;
}

const LEFT_COL_W = 236;
const ROW_H = 54;
const HEADER_H = 46;
const BAR_H = 34;

const CATEGORY_COLORS = [
  '#2563EB', // blue
  '#7C3AED', // violet
  '#0D9488', // teal
  '#EA580C', // orange
  '#0284C7', // sky
  '#4F46E5', // indigo
  '#059669', // emerald
  '#BE185D', // pink
];

function categoryColor(cat?: string): string {
  if (!cat) return '#3B82F6';
  let hash = 0;
  for (let i = 0; i < cat.length; i++) {
    hash = (hash * 31 + cat.charCodeAt(i)) | 0;
  }
  return CATEGORY_COLORS[Math.abs(hash) % CATEGORY_COLORS.length];
}

function fmtShort(iso?: string | null): string {
  if (!iso) return '-';
  const d = dayjs(iso);
  return d.isValid() ? d.format('MM/DD HH:mm') : iso;
}

function toMs(iso?: string | null): number {
  if (!iso) return 0;
  const t = dayjs(iso).valueOf();
  return Number.isFinite(t) ? t : 0;
}

export default function SandboxGantt({
  baseStartTime,
  resources,
  engineResult,
  onToggleDowntime,
  loading,
}: SandboxGanttProps) {
  const [viewMode, setViewMode] = useState<'hour' | 'day'>('hour');
  const [zoom, setZoom] = useState<number>(100);
  const [manualShifts, setManualShifts] = useState<Record<string, number>>({});
  const dragRef = useRef<{
    taskId: string;
    workOrderId: string;
    seq: number;
    startClientX: number;
    originDelta: number;
    dragging: boolean;
  } | null>(null);
  const [activeDragId, setActiveDragId] = useState<string | null>(null);

  const pxPerHour = useMemo(() => {
    const base = viewMode === 'hour' ? 24 : 13;
    return base * (zoom / 100);
  }, [viewMode, zoom]);

  const loadMap = useMemo(() => {
    const m = new Map<string, ResourceLoadItem>();
    for (const item of engineResult.resourceLoad || []) {
      m.set(item.resourceId, item);
    }
    return m;
  }, [engineResult.resourceLoad]);

  const displayTasks = useMemo(() => {
    return engineResult.tasks.map((t) => {
      if (t.locked) return t;
      const delta = manualShifts[t.id] || 0;
      if (!delta) return t;
      const newStart = dayjs(toMs(t.start) + delta);
      const newEnd = dayjs(toMs(t.end) + delta);
      const delayed = t.dueDate ? newEnd.valueOf() > toMs(t.dueDate) : t.delayed;
      const matViolation = t.materialReadyTime ? newStart.valueOf() < toMs(t.materialReadyTime) : t.materialViolation;
      return {
        ...t,
        start: newStart.format('YYYY-MM-DDTHH:mm:ss'),
        end: newEnd.format('YYYY-MM-DDTHH:mm:ss'),
        delayed,
        materialViolation: matViolation,
        status: delayed ? 'delayed' : 'scheduled',
      };
    });
  }, [engineResult.tasks, manualShifts]);

  // 实时检测手动拖拽后出现的同机台时间重叠冲突
  const conflictTaskIds = useMemo(() => {
    const conflicts = new Set<string>();
    const byRes = new Map<string, SandboxTaskResult[]>();
    for (const t of displayTasks) {
      const list = byRes.get(t.resourceId) || [];
      list.push(t);
      byRes.set(t.resourceId, list);
    }
    for (const list of byRes.values()) {
      list.sort((a, b) => toMs(a.start) - toMs(b.start));
      for (let i = 0; i < list.length - 1; i++) {
        if (toMs(list[i].end) > toMs(list[i + 1].start) + 60_000) {
          conflicts.add(list[i].id);
          conflicts.add(list[i + 1].id);
        }
      }
    }
    return conflicts;
  }, [displayTasks]);

  const { timelineStartMs, totalHours, timelineWidth } = useMemo(() => {
    const baseMs = toMs(baseStartTime) || dayjs().startOf('day').add(8, 'hour').valueOf();
    let minMs = baseMs;
    let maxMs = baseMs + 48 * 3600_000;
    for (const t of displayTasks) {
      const s = toMs(t.start);
      const e = toMs(t.end);
      if (s > 0 && s < minMs) minMs = s;
      if (e > maxMs) maxMs = e;
    }
    for (const r of resources) {
      if (r.downtimeHours > 0 && r.downtimeStart) {
        const de = toMs(r.downtimeStart) + r.downtimeHours * 3600_000;
        if (de > maxMs) maxMs = de;
      }
    }
    const alignedStart = dayjs(minMs).startOf('hour').subtract(1, 'hour').valueOf();
    const hours = Math.max(48, Math.ceil((maxMs - alignedStart) / 3600_000) + 4);
    return {
      timelineStartMs: alignedStart,
      totalHours: hours,
      timelineWidth: Math.max(920, Math.round(hours * pxPerHour)),
    };
  }, [baseStartTime, displayTasks, resources, pxPerHour]);

  const msToX = (ms: number) => ((ms - timelineStartMs) / 3600_000) * pxPerHour;

  const ticks = useMemo(() => {
    const stepHours = viewMode === 'hour' ? (pxPerHour < 18 ? 6 : 4) : 12;
    const arr: { x: number; label: string; isDay: boolean }[] = [];
    for (let h = 0; h <= totalHours; h += stepHours) {
      const d = dayjs(timelineStartMs + h * 3600_000);
      const isDay = d.hour() === 0;
      arr.push({
        x: h * pxPerHour,
        label: isDay || h === 0 ? d.format('MM/DD HH:mm') : d.format('HH:mm'),
        isDay,
      });
    }
    return arr;
  }, [timelineStartMs, totalHours, pxPerHour, viewMode]);

  const resIndexMap = useMemo(() => {
    const m = new Map<string, number>();
    resources.forEach((r, idx) => m.set(r.id, idx));
    return m;
  }, [resources]);

  const taskPosMap = useMemo(() => {
    const m = new Map<string, { x: number; w: number; y: number }>();
    for (const t of displayTasks) {
      const rowIdx = resIndexMap.get(t.resourceId);
      if (rowIdx === undefined) continue;
      const x = msToX(toMs(t.start));
      const w = Math.max(20, msToX(toMs(t.end)) - x);
      const y = HEADER_H + rowIdx * ROW_H + (ROW_H - BAR_H) / 2;
      m.set(t.id, { x, w, y });
    }
    return m;
  }, [displayTasks, resIndexMap, timelineStartMs, pxPerHour]);

  const hasManualEdit = Object.keys(manualShifts).length > 0;

  const onBarMouseDown = (e: React.MouseEvent, task: SandboxTaskResult) => {
    if (e.button !== 0 || task.locked) return;
    e.stopPropagation();
    dragRef.current = {
      taskId: task.id,
      workOrderId: task.workOrderId,
      seq: task.seq,
      startClientX: e.clientX,
      originDelta: manualShifts[task.id] || 0,
      dragging: true,
    };
    setActiveDragId(task.id);
  };

  const onSvgMouseMove = (e: React.MouseEvent) => {
    const d = dragRef.current;
    if (!d || !d.dragging) return;
    const dxPx = e.clientX - d.startClientX;
    const rawDeltaMs = (dxPx / pxPerHour) * 3600_000;
    const snappedMs = Math.round(rawDeltaMs / (15 * 60_000)) * (15 * 60_000);
    const nextDelta = d.originDelta + snappedMs;

    setManualShifts((prev) => {
      const updated = { ...prev };
      for (const t of engineResult.tasks) {
        if (!t.locked && t.workOrderId === d.workOrderId && t.seq >= d.seq) {
          if (Math.abs(nextDelta) < 60_000) delete updated[t.id];
          else updated[t.id] = nextDelta;
        }
      }
      return updated;
    });
  };

  const onSvgMouseUp = () => {
    if (!dragRef.current) return;
    dragRef.current = null;
    setActiveDragId(null);
  };

  const svgHeight = HEADER_H + resources.length * ROW_H + 16;

  return (
    <div
      style={{
        background: '#fff',
        borderRadius: 12,
        border: '1px solid #e2e8f0',
        boxShadow: '0 4px 18px rgba(15, 23, 42, 0.05)',
        overflow: 'hidden',
      }}
    >
      {/* 工具条与图例 */}
      <div
        style={{
          padding: '10px 16px',
          borderBottom: '1px solid #f1f5f9',
          display: 'flex',
          flexWrap: 'wrap',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 10,
          background: '#f8fafc',
        }}
      >
        <Space wrap size={10}>
          <Radio.Group
            size="small"
            value={viewMode}
            onChange={(e) => setViewMode(e.target.value)}
            optionType="button"
            buttonStyle="solid"
          >
            <Radio.Button value="hour">小时视图</Radio.Button>
            <Radio.Button value="day">全景日视图</Radio.Button>
          </Radio.Group>
          <div style={{ display: 'flex', alignItems: 'center', gap: 6, width: 124 }}>
            <span style={{ fontSize: 12, color: '#64748b', whiteSpace: 'nowrap' }}>缩放</span>
            <Slider min={60} max={200} step={10} value={zoom} onChange={setZoom} style={{ flex: 1, margin: 0 }} />
          </div>
          {hasManualEdit && (
            <Space size={6}>
              <Tag
                color={conflictTaskIds.size > 0 ? 'error' : 'processing'}
                icon={conflictTaskIds.size > 0 ? <WarningOutlined /> : undefined}
              >
                {conflictTaskIds.size > 0
                  ? `机台冲突 ${conflictTaskIds.size} 处`
                  : '已手动微调（后续工序自动顺延）'}
              </Tag>
              <Button
                size="small"
                icon={<UndoOutlined />}
                onClick={() => {
                  setManualShifts({});
                  message.success('已恢复后端引擎排程结果');
                }}
              >
                恢复引擎解
              </Button>
            </Space>
          )}
        </Space>

        <Space wrap size={10} style={{ fontSize: 12, color: '#475569' }}>
          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
            <LockOutlined style={{ color: '#64748b' }} />
            在制锁定
          </span>
          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
            <i style={{ width: 3, height: 12, background: '#0891b2', display: 'inline-block' }} />
            PO 到货卡点
          </span>
          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
            <i
              style={{
                width: 14,
                height: 10,
                borderRadius: 2,
                background: 'repeating-linear-gradient(45deg,#cbd5e1,#cbd5e1 3px,#f1f5f9 3px,#f1f5f9 6px)',
                border: '1px solid #94a3b8',
                display: 'inline-block',
              }}
            />
            换线损耗
          </span>
          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
            <i style={{ width: 12, height: 10, borderRadius: 2, border: '2px dashed #dc2626', background: '#fef2f2', display: 'inline-block' }} />
            缺料虚排
          </span>
          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
            <i style={{ width: 12, height: 10, borderRadius: 2, border: '2px solid #EF4444', background: '#fff', display: 'inline-block' }} />
            超期
          </span>
          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
            <i style={{ width: 12, height: 10, borderRadius: 2, border: '2px solid #F59E0B', background: '#fffbeb', display: 'inline-block' }} />
            关键路径
          </span>
          <span style={{ display: 'inline-flex', alignItems: 'center', gap: 4 }}>
            <i style={{ width: 12, height: 10, borderRadius: 2, background: '#dc2626', display: 'inline-block' }} />
            急单
          </span>
        </Space>
      </div>

      {/* 主甘特区域 */}
      <div style={{ display: 'flex', position: 'relative', opacity: loading ? 0.65 : 1, transition: 'opacity .2s' }}>
        {/* 左侧固定设备列 */}
        <div
          style={{
            width: LEFT_COL_W,
            minWidth: LEFT_COL_W,
            borderRight: '1px solid #e2e8f0',
            background: '#fff',
            zIndex: 2,
          }}
        >
          <div
            style={{
              height: HEADER_H,
              padding: '0 12px',
              borderBottom: '1px solid #e2e8f0',
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'space-between',
              fontSize: 12,
              fontWeight: 600,
              color: '#334155',
              background: '#f8fafc',
            }}
          >
            <span>设备 / 产线 ({resources.length})</span>
            <span style={{ color: '#94a3b8', fontWeight: 400 }}>负荷 / 故障</span>
          </div>

          {resources.map((r) => {
            const load = loadMap.get(r.id);
            const util = load?.utilizationPct ?? 0;
            const isBottleneck = util >= 85;
            const isDown = (r.downtimeHours || 0) > 0;
            return (
              <div
                key={r.id}
                style={{
                  height: ROW_H,
                  padding: '6px 10px',
                  borderBottom: '1px solid #f1f5f9',
                  display: 'flex',
                  flexDirection: 'column',
                  justifyContent: 'center',
                  background: isDown ? '#fff5f5' : isBottleneck ? '#fffbeb' : '#fff',
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 4 }}>
                  <div style={{ minWidth: 0, display: 'flex', alignItems: 'center', gap: 4 }}>
                    <span
                      style={{
                        fontSize: 12.5,
                        fontWeight: 600,
                        color: isDown ? '#b91c1c' : '#0f172a',
                        whiteSpace: 'nowrap',
                        overflow: 'hidden',
                        textOverflow: 'ellipsis',
                      }}
                    >
                      {r.name}
                    </span>
                    {isBottleneck && !isDown && (
                      <Tag color="warning" style={{ margin: 0, fontSize: 10, lineHeight: '15px', padding: '0 3px' }}>
                        瓶颈
                      </Tag>
                    )}
                  </div>
                  <Tooltip title={isDown ? '恢复机台并由后端重排' : '模拟机台故障停机 4 小时，后端自动绕行'}>
                    <Button
                      size="small"
                      type={isDown ? 'primary' : 'text'}
                      danger
                      icon={<ToolOutlined />}
                      onClick={() => onToggleDowntime(r.id)}
                      style={{ fontSize: 11, padding: '0 5px', height: 21 }}
                    >
                      {isDown ? '恢复' : '故障'}
                    </Button>
                  </Tooltip>
                </div>
                <div style={{ display: 'flex', alignItems: 'center', gap: 6, marginTop: 4 }}>
                  <div style={{ flex: 1, height: 5, borderRadius: 3, background: '#e2e8f0', overflow: 'hidden' }}>
                    <div
                      style={{
                        width: `${Math.min(100, util)}%`,
                        height: '100%',
                        borderRadius: 3,
                        background: util >= 85 ? '#ef4444' : util >= 65 ? '#2563eb' : '#10b981',
                      }}
                    />
                  </div>
                  <span style={{ fontSize: 11, color: '#64748b', width: 34, textAlign: 'right' }}>
                    {util.toFixed(0)}%
                  </span>
                </div>
              </div>
            );
          })}
        </div>

        {/* 右侧时间轴 SVG */}
        <div
          style={{ flex: 1, overflowX: 'auto', overflowY: 'hidden', userSelect: 'none' }}
          onMouseMove={onSvgMouseMove}
          onMouseUp={onSvgMouseUp}
          onMouseLeave={onSvgMouseUp}
        >
          <svg width={timelineWidth} height={svgHeight} style={{ display: 'block' }}>
            <defs>
              <pattern id="sb-co-hatch" width="8" height="8" patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
                <line x1="0" y1="0" x2="0" y2="8" stroke="rgba(255,255,255,0.5)" strokeWidth="3" />
              </pattern>
              <pattern id="sb-wip-hatch" width="8" height="8" patternUnits="userSpaceOnUse" patternTransform="rotate(-45)">
                <rect width="8" height="8" fill="#64748b" />
                <line x1="0" y1="0" x2="0" y2="8" stroke="rgba(255,255,255,0.18)" strokeWidth="3" />
              </pattern>
              <pattern id="sb-down-hatch" width="10" height="10" patternUnits="userSpaceOnUse" patternTransform="rotate(45)">
                <rect width="10" height="10" fill="rgba(239,68,68,0.10)" />
                <line x1="0" y1="0" x2="0" y2="10" stroke="rgba(239,68,68,0.30)" strokeWidth="2.5" />
              </pattern>
              <marker id="sb-arrow" markerWidth="6" markerHeight="6" refX="5" refY="3" orient="auto">
                <path d="M0,0 L6,3 L0,6 Z" fill="#94a3b8" />
              </marker>
            </defs>

            <rect x={0} y={0} width={timelineWidth} height={HEADER_H} fill="#f8fafc" />
            <line x1={0} y1={HEADER_H} x2={timelineWidth} y2={HEADER_H} stroke="#e2e8f0" />

            {ticks.map((tk, i) => (
              <g key={i}>
                <line
                  x1={tk.x}
                  y1={tk.isDay ? 0 : HEADER_H - 8}
                  x2={tk.x}
                  y2={svgHeight}
                  stroke={tk.isDay ? '#cbd5e1' : '#f1f5f9'}
                  strokeDasharray={tk.isDay ? undefined : '3,3'}
                />
                <text
                  x={tk.x + 4}
                  y={tk.isDay ? 18 : 34}
                  fontSize={tk.isDay ? 11 : 10}
                  fontWeight={tk.isDay ? 600 : 400}
                  fill={tk.isDay ? '#334155' : '#64748b'}
                >
                  {tk.label}
                </text>
              </g>
            ))}

            {/* 泳道横线 + 故障停机区 */}
            {resources.map((r, idx) => {
              const rowY = HEADER_H + idx * ROW_H;
              const isDown = (r.downtimeHours || 0) > 0 && r.downtimeStart;
              const downX = isDown ? msToX(toMs(r.downtimeStart)) : 0;
              const downW = isDown ? Math.max(16, r.downtimeHours * pxPerHour) : 0;
              return (
                <g key={r.id}>
                  <rect
                    x={0}
                    y={rowY}
                    width={timelineWidth}
                    height={ROW_H}
                    fill={idx % 2 === 1 ? '#fafbfc' : '#ffffff'}
                  />
                  <line x1={0} y1={rowY + ROW_H} x2={timelineWidth} y2={rowY + ROW_H} stroke="#f1f5f9" />
                  {isDown && (
                    <g>
                      <rect
                        x={downX}
                        y={rowY + 4}
                        width={downW}
                        height={ROW_H - 8}
                        rx={4}
                        fill="url(#sb-down-hatch)"
                        stroke="#ef4444"
                        strokeDasharray="4,2"
                      />
                      <text x={downX + 6} y={rowY + 18} fontSize={10} fontWeight={600} fill="#b91c1c">
                        故障停机 {r.downtimeHours}h
                      </text>
                    </g>
                  )}
                </g>
              );
            })}

            {/* 工序 FS 依赖连线 */}
            {engineResult.links.map((lk) => {
              const fromPos = taskPosMap.get(lk.from);
              const toPos = taskPosMap.get(lk.to);
              if (!fromPos || !toPos) return null;
              const x1 = fromPos.x + fromPos.w;
              const y1 = fromPos.y + BAR_H / 2;
              const x2 = toPos.x;
              const y2 = toPos.y + BAR_H / 2;
              const midX = x2 >= x1 ? x1 + Math.min(14, (x2 - x1) / 2) : x1 + 8;
              const d =
                x2 >= x1
                  ? `M${x1},${y1} L${midX},${y1} L${midX},${y2} L${x2 - 2},${y2}`
                  : `M${x1},${y1} L${x1 + 6},${y1} L${x1 + 6},${(y1 + y2) / 2} L${x2 - 6},${(y1 + y2) / 2} L${x2 - 6},${y2} L${x2 - 2},${y2}`;
              return (
                <path
                  key={lk.id}
                  d={d}
                  fill="none"
                  stroke="#94a3b8"
                  strokeOpacity={0.48}
                  strokeWidth={1.1}
                  markerEnd="url(#sb-arrow)"
                />
              );
            })}

            {/* 采购在途 PO 到货卡点竖线 */}
            {displayTasks
              .filter((t) => !t.locked && t.materialReadyTime)
              .map((t) => {
                const rowIdx = resIndexMap.get(t.resourceId);
                if (rowIdx === undefined) return null;
                const poX = msToX(toMs(t.materialReadyTime));
                const rowY = HEADER_H + rowIdx * ROW_H;
                return (
                  <g key={`po-${t.id}`}>
                    <line
                      x1={poX}
                      y1={rowY + 2}
                      x2={poX}
                      y2={rowY + ROW_H - 2}
                      stroke={t.materialViolation ? '#dc2626' : '#0891b2'}
                      strokeWidth={2}
                      strokeDasharray="3,2"
                    />
                    <circle cx={poX} cy={rowY + 5} r={3.5} fill={t.materialViolation ? '#dc2626' : '#0891b2'} />
                  </g>
                );
              })}

            {/* 排程任务条 */}
            {displayTasks.map((t) => {
              const pos = taskPosMap.get(t.id);
              if (!pos) return null;
              const isLocked = !!t.locked;
              const isConflict = conflictTaskIds.has(t.id);
              const fill = isLocked
                ? 'url(#sb-wip-hatch)'
                : t.isRush
                ? '#dc2626'
                : categoryColor(t.category);
              const strokeColor = isConflict
                ? '#7f1d1d'
                : t.materialViolation
                ? '#dc2626'
                : isLocked
                ? '#475569'
                : t.delayed
                ? '#EF4444'
                : t.critical
                ? '#F59E0B'
                : 'rgba(255,255,255,0.65)';
              const strokeW = isConflict || t.materialViolation || t.delayed || t.critical ? 2.2 : 1;
              const dashArray = t.materialViolation ? '4,2' : undefined;
              const coWidth =
                !isLocked && t.changeoverMinutes > 0
                  ? Math.min(pos.w * 0.45, Math.max(7, (t.changeoverMinutes / 60) * pxPerHour))
                  : 0;
              const isDragging = activeDragId === t.id;

              const detailContent = (
                <div style={{ maxWidth: 280, fontSize: 12, lineHeight: 1.7 }}>
                  <div style={{ fontWeight: 700, marginBottom: 4, color: '#0f172a' }}>
                    {isLocked ? '🔒 ' : ''}
                    {t.workOrderNo} · {t.name}
                    {t.isRush && <Tag color="red" style={{ marginLeft: 6 }}>VIP急单</Tag>}
                    {isLocked && <Tag style={{ marginLeft: 6 }}>在制锁定</Tag>}
                  </div>
                  <div>产品：{t.productName}</div>
                  <div>设备：{t.resourceName}</div>
                  <div>品类：{t.category || '默认'}</div>
                  <div>计划：{fmtShort(t.start)} ~ {fmtShort(t.end)}</div>
                  <div>总时长：{t.durationHours}h{t.changeoverMinutes > 0 ? `（含换线 ${t.changeoverMinutes}min）` : ''}</div>
                  {t.materialReadyTime && (
                    <div style={{ color: t.materialViolation ? '#dc2626' : '#0e7490', fontWeight: 600 }}>
                      PO 到货：{t.materialName || '采购物料'} · {fmtShort(t.materialReadyTime)}
                      {t.materialViolation ? '（⚠ 缺料虚排！）' : '（✓ 已齐套放行）'}
                    </div>
                  )}
                  {!isLocked && (
                    <div>
                      交期：{fmtShort(t.dueDate)}{' '}
                      {t.delayed ? <Tag color="error">超期</Tag> : <Tag color="success">按期</Tag>}
                    </div>
                  )}
                  {t.constraintHits?.length > 0 && (
                    <div style={{ marginTop: 4, display: 'flex', flexWrap: 'wrap', gap: 4 }}>
                      {t.constraintHits.map((h, i) => (
                        <Tag key={i} color={h.includes('缺料') ? 'error' : undefined} style={{ margin: 0, fontSize: 11 }}>
                          {h}
                        </Tag>
                      ))}
                    </div>
                  )}
                </div>
              );

              return (
                <Popover key={t.id} content={detailContent} trigger="hover" placement="top">
                  <g
                    style={{ cursor: isLocked ? 'not-allowed' : isDragging ? 'grabbing' : 'grab' }}
                    onMouseDown={(e) => onBarMouseDown(e, t)}
                  >
                    <rect
                      x={pos.x}
                      y={pos.y}
                      width={pos.w}
                      height={BAR_H}
                      rx={5}
                      fill={fill}
                      fillOpacity={isDragging ? 0.72 : isLocked ? 0.9 : 0.92}
                      stroke={strokeColor}
                      strokeWidth={strokeW}
                      strokeDasharray={dashArray}
                    />
                    {coWidth > 0 && (
                      <rect x={pos.x} y={pos.y} width={coWidth} height={BAR_H} rx={5} fill="url(#sb-co-hatch)" />
                    )}
                    {pos.w >= 38 && (
                      <text
                        x={pos.x + coWidth + 5}
                        y={pos.y + 14}
                        fontSize={10}
                        fontWeight={600}
                        fill="#fff"
                      >
                        {isLocked ? '🔒 ' : t.materialViolation ? '⚠ ' : t.isRush ? '⚡ ' : ''}
                        {t.workOrderNo.length > 10 ? t.workOrderNo.slice(0, 10) : t.workOrderNo}
                      </text>
                    )}
                    {pos.w >= 54 && (
                      <text
                        x={pos.x + coWidth + 5}
                        y={pos.y + 27}
                        fontSize={9.5}
                        fill="rgba(255,255,255,0.88)"
                      >
                        {t.name.length > 7 ? `${t.name.slice(0, 6)}…` : t.name}
                      </text>
                    )}
                    {t.delayed && !isLocked && (
                      <circle cx={pos.x + pos.w - 5} cy={pos.y + 5} r={4.5} fill="#ef4444" stroke="#fff" strokeWidth={1.1} />
                    )}
                  </g>
                </Popover>
              );
            })}
          </svg>
        </div>
      </div>

      {/* 底部轻提示 */}
      <div
        style={{
          padding: '7px 16px',
          background: '#f8fafc',
          borderTop: '1px solid #f1f5f9',
          fontSize: 12,
          color: '#64748b',
          display: 'flex',
          flexWrap: 'wrap',
          justifyContent: 'space-between',
          gap: 8,
        }}
      >
        <span>
          <ThunderboltOutlined style={{ color: '#2563eb', marginRight: 4 }} />
          交互提示：<strong>灰色 🔒 在制任务不可拖动</strong>；其余工序可横向拖动体验同单自动顺延；点击左侧<strong>「故障」</strong>按钮触发后端实时绕行重排。
        </span>
        <span>
          <ExclamationCircleOutlined style={{ marginRight: 4 }} />
          100% 后端 OptaPlanner (Bavet) 实算 · 无状态不落库
        </span>
      </div>
    </div>
  );
}
