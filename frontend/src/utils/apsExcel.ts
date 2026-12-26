import * as XLSX from 'xlsx';
import dayjs from 'dayjs';
import type {
  SandboxChangeoverRule,
  SandboxEngineResult,
  SandboxOperation,
  SandboxProblem,
  SandboxResource,
  SandboxWorkOrder,
} from '../api/apsSandbox';

export interface ExcelColumnMapping {
  orderNo: string;
  productName: string;
  opName: string;
  durationHours: string;
  dueDate: string;
  priority?: string;
  resourceName?: string;
  category?: string;
}

export interface ParsedExcelSheet {
  headers: string[];
  rows: Record<string, unknown>[];
  guessedMapping: ExcelColumnMapping;
  fileName: string;
}

export interface ExcelImportResult {
  problem: SandboxProblem;
  warnings: string[];
  importedOrders: number;
  importedOps: number;
}

const MAX_ORDERS = 40;
const MAX_OPS = 160;

const PRIORITY_MAP: Record<string, SandboxWorkOrder['priority']> = {
  critical: 'critical',
  特急: 'critical',
  加急: 'critical',
  最高: 'critical',
  urgent: 'urgent',
  紧急: 'urgent',
  high: 'high',
  高: 'high',
  normal: 'normal',
  medium: 'normal',
  中: 'normal',
  普通: 'normal',
  常规: 'normal',
  low: 'low',
  低: 'low',
};

const PRIORITY_LABEL: Record<string, string> = {
  critical: '特急',
  urgent: '紧急',
  high: '高',
  normal: '普通',
  low: '低',
};

function fmtDt(iso?: string | null): string {
  if (!iso) return '';
  const d = dayjs(iso);
  return d.isValid() ? d.format('YYYY-MM-DD HH:mm') : String(iso);
}

/** 导出当前沙盘剧本为极简“单表 Excel”模板，用户改几行即可回传试排 */
export function exportProblemToExcel(problem: SandboxProblem): void {
  const resNameById = new Map(problem.resources.map((r) => [r.id, r.name]));
  const rows: Record<string, string | number>[] = [];

  for (const wo of problem.workOrders) {
    const ops = [...wo.operations].sort((a, b) => a.seq - b.seq);
    for (const op of ops) {
      const resNames = (op.availableResourceIds || [])
        .map((id) => resNameById.get(id) || id)
        .join(', ');
      rows.push({
        订单号: wo.orderNo,
        产品名称: wo.productName,
        工序序号: op.seq,
        工序名称: op.name,
        '工时(小时)': Number((op.durationMinutes / 60).toFixed(2)),
        要求交期: fmtDt(wo.dueDate),
        优先级: PRIORITY_LABEL[wo.priority] || wo.priority || '普通',
        '可用设备(留空自动分配)': resNames,
        换线品类: op.category || '默认',
      });
    }
  }

  const guide = [
    { 项: '1. 必填列（5列）', 说明: '订单号、产品名称、工序名称、工时(小时)、要求交期' },
    { 项: '2. 同单多工序', 说明: '相同「订单号」的多行会自动按先后顺序串成工艺路线' },
    { 项: '3. 可用设备', 说明: '可填设备名（逗号分隔），留空时自动分配给所有设备' },
    { 项: '4. 换线品类', 说明: '相邻任务切换品类时自动计算换线时间（默认 30 分钟）' },
    { 项: '5. 在线容量上限', 说明: `最多支持 ${MAX_ORDERS} 张工单、${MAX_OPS} 道工序；私有化版本无限制` },
  ];

  const wb = XLSX.utils.book_new();
  const ws1 = XLSX.utils.json_to_sheet(rows);
  ws1['!cols'] = [
    { wch: 14 }, { wch: 20 }, { wch: 10 }, { wch: 14 }, { wch: 12 },
    { wch: 18 }, { wch: 10 }, { wch: 30 }, { wch: 14 },
  ];
  XLSX.utils.book_append_sheet(wb, ws1, '生产排程工单表');

  const ws2 = XLSX.utils.json_to_sheet(guide);
  ws2['!cols'] = [{ wch: 20 }, { wch: 62 }];
  XLSX.utils.book_append_sheet(wb, ws2, '填写说明');

  const fname = `智排APS_排程模板_${problem.scenarioId}_${dayjs().format('MMDD')}.xlsx`;
  XLSX.writeFile(wb, fname);
}

/** 导出排程结果派工表（可直接打印或发给车间班组长） */
export function exportScheduleToExcel(_problem: SandboxProblem, result: SandboxEngineResult): void {
  const sorted = [...result.tasks].sort((a, b) => {
    if (a.resourceName !== b.resourceName) return a.resourceName.localeCompare(b.resourceName, 'zh-CN');
    return a.start.localeCompare(b.start);
  });

  const rows = sorted.map((t) => ({
    设备名称: t.resourceName,
    工单号: t.workOrderNo,
    产品名称: t.productName,
    工序序号: t.seq,
    工序名称: t.name,
    任务类型: t.locked ? '在制锁定' : t.isRush ? 'VIP急单' : '计划排程',
    换线品类: t.category || '-',
    计划开始: fmtDt(t.start),
    计划结束: fmtDt(t.end),
    '含换线总时长(h)': t.durationHours,
    '换线耗时(min)': t.changeoverMinutes,
    要求交期: fmtDt(t.dueDate),
    交期状态: t.locked ? '执行中' : t.materialViolation ? '缺料预警' : t.delayed ? '已超期' : '按期',
    关键路径: t.critical ? '是' : '否',
  }));

  const wb = XLSX.utils.book_new();
  const ws = XLSX.utils.json_to_sheet(rows);
  ws['!cols'] = [
    { wch: 16 }, { wch: 14 }, { wch: 20 }, { wch: 10 }, { wch: 14 }, { wch: 12 },
    { wch: 18 }, { wch: 18 }, { wch: 14 }, { wch: 14 }, { wch: 18 }, { wch: 10 }, { wch: 10 },
  ];
  XLSX.utils.book_append_sheet(wb, ws, '车间排程派工表');

  const engineTag = result.engine === 'optaplanner' ? 'OptaPlanner优化' : '传统排队';
  XLSX.writeFile(wb, `智排APS_派工表_${engineTag}_${dayjs().format('YYYYMMDD_HHmm')}.xlsx`);
}

function guessCol(headers: string[], pattern: RegExp): string {
  const hit = headers.find((h) => pattern.test(h));
  return hit || '';
}

export function autoGuessMapping(headers: string[]): ExcelColumnMapping {
  return {
    orderNo: guessCol(headers, /订单号|工单号|工单编号|单号|order/i),
    productName: guessCol(headers, /产品|物料|品名|名称|product|item/i),
    opName: guessCol(headers, /工序名称|工序|工艺|步骤|operation|\bop\b/i),
    durationHours: guessCol(headers, /工时|时长|耗时|小时|duration|hours/i),
    dueDate: guessCol(headers, /交期|交货|完工|截止|due|deadline/i),
    priority: guessCol(headers, /优先级|紧急|急缓|priority/i),
    resourceName: guessCol(headers, /设备|机台|产线|资源|resource|machine/i),
    category: guessCol(headers, /换线|品类|颜色|材质|分组|category/i),
  };
}

/** 读取用户上传的任意 .xlsx / .xls / .csv 文件 */
export async function parseExcelFile(file: File): Promise<ParsedExcelSheet> {
  const buffer = await file.arrayBuffer();
  const wb = XLSX.read(buffer, { type: 'array', cellDates: true });
  const firstSheetName = wb.SheetNames[0];
  if (!firstSheetName) {
    throw new Error('文件中没有找到有效工作表');
  }
  const sheet = wb.Sheets[firstSheetName];
  const rawRows = XLSX.utils.sheet_to_json<Record<string, unknown>>(sheet, { defval: '' });
  if (rawRows.length === 0) {
    throw new Error('工作表中没有数据行');
  }
  const headers = Object.keys(rawRows[0]).map((h) => String(h).trim()).filter(Boolean);
  return {
    headers,
    rows: rawRows,
    guessedMapping: autoGuessMapping(headers),
    fileName: file.name,
  };
}

function parseExcelDate(val: unknown, fallbackIso: string): string {
  if (val instanceof Date && !isNaN(val.getTime())) {
    return dayjs(val).format('YYYY-MM-DDTHH:mm:ss');
  }
  if (typeof val === 'number' && val > 20000) {
    // Excel serial date
    const utcMs = Math.round((val - 25569) * 86400 * 1000);
    return dayjs(utcMs).format('YYYY-MM-DDTHH:mm:ss');
  }
  const str = String(val ?? '').trim();
  if (!str) return fallbackIso;
  const normalized = str.replace(/\//g, '-').replace(' ', 'T');
  const d = dayjs(normalized);
  if (d.isValid()) {
    if (str.length <= 10) return d.hour(18).minute(0).second(0).format('YYYY-MM-DDTHH:mm:ss');
    return d.format('YYYY-MM-DDTHH:mm:ss');
  }
  return fallbackIso;
}

/** 按用户确认的列名映射，构建可直接在沙盘中求解的 SandboxProblem */
export function buildProblemFromExcel(
  rows: Record<string, unknown>[],
  mapping: ExcelColumnMapping,
  baseProblem: SandboxProblem,
): ExcelImportResult {
  const warnings: string[] = [];
  const baseResources = new Map<string, SandboxResource>();
  const resByName = new Map<string, SandboxResource>();
  for (const r of baseProblem.resources) {
    baseResources.set(r.id, { ...r, downtimeStart: null, downtimeHours: 0 });
    resByName.set(r.name.trim(), baseResources.get(r.id)!);
    resByName.set(r.code.trim(), baseResources.get(r.id)!);
    resByName.set(r.id.trim(), baseResources.get(r.id)!);
  }

  const orderMap = new Map<string, SandboxWorkOrder>();
  const categories = new Set<string>();
  const defaultDue = dayjs(baseProblem.baseStartTime).add(2, 'day').hour(18).minute(0).second(0).format('YYYY-MM-DDTHH:mm:ss');

  let totalOps = 0;
  let autoResIdx = 1;

  for (let i = 0; i < rows.length; i++) {
    const row = rows[i];
    const orderNo = String(row[mapping.orderNo] ?? '').trim();
    const opName = String(row[mapping.opName] ?? '').trim();
    if (!orderNo && !opName) continue;

    if (!orderNo) {
      warnings.push(`第 ${i + 2} 行缺少订单号，已跳过`);
      continue;
    }
    if (totalOps >= MAX_OPS) {
      warnings.push(`已超过在线沙盘工序上限（${MAX_OPS} 道），后续行已截断`);
      break;
    }

    const productName = String(row[mapping.productName] ?? '').trim() || orderNo;
    const rawHours = Number(String(row[mapping.durationHours] ?? '').replace(/[^\d.]/g, ''));
    const durationMinutes = Number.isFinite(rawHours) && rawHours > 0 ? Math.max(15, Math.round(rawHours * 60)) : 60;
    if (!(Number.isFinite(rawHours) && rawHours > 0)) {
      warnings.push(`第 ${i + 2} 行（${orderNo}）工时无效，已默认设为 1 小时`);
    }

    const dueDate = parseExcelDate(row[mapping.dueDate], defaultDue);
    const rawPrio = mapping.priority ? String(row[mapping.priority] ?? '').trim().toLowerCase() : '';
    const priority = PRIORITY_MAP[rawPrio] || 'normal';
    const category = mapping.category ? String(row[mapping.category] ?? '').trim() || '默认' : '默认';
    categories.add(category);

    // 解析可用设备
    let availResIds: string[] = [];
    const rawRes = mapping.resourceName ? String(row[mapping.resourceName] ?? '').trim() : '';
    if (rawRes) {
      const tokens = rawRes.split(/[,，;；/、]/).map((s) => s.trim()).filter(Boolean);
      for (const tok of tokens) {
        let matched = resByName.get(tok);
        if (!matched && baseResources.size < 20) {
          const newId = `IMP-${autoResIdx++}`;
          matched = {
            id: newId,
            code: newId,
            name: tok,
            type: 'machine',
            skillIds: [],
            downtimeStart: null,
            downtimeHours: 0,
          };
          baseResources.set(newId, matched);
          resByName.set(tok, matched);
        }
        if (matched && !availResIds.includes(matched.id)) {
          availResIds.push(matched.id);
        }
      }
    }

    let wo = orderMap.get(orderNo);
    if (!wo) {
      if (orderMap.size >= MAX_ORDERS) {
        warnings.push(`已超过在线沙盘工单上限（${MAX_ORDERS} 张），后续新工单已跳过`);
        continue;
      }
      wo = {
        id: orderNo,
        orderNo,
        productName,
        quantity: 1,
        priority,
        dueDate,
        isRush: priority === 'critical',
        operations: [],
      };
      orderMap.set(orderNo, wo);
    }

    const op: SandboxOperation = {
      id: `${orderNo}-OP-${wo.operations.length + 1}`,
      seq: (wo.operations.length + 1) * 10,
      name: opName || `工序 ${wo.operations.length + 1}`,
      durationMinutes,
      availableResourceIds: availResIds,
      preferredResourceId: availResIds[0] || null,
      requiredSkillId: null,
      category,
    };
    wo.operations.push(op);
    totalOps++;
  }

  const allResources = Array.from(baseResources.values());
  const allResIds = allResources.map((r) => r.id);
  const orders = Array.from(orderMap.values());

  // 留空设备的工序默认可分配到全部设备
  for (const wo of orders) {
    for (const op of wo.operations) {
      if (!op.availableResourceIds.length) {
        op.availableResourceIds = [...allResIds];
        op.preferredResourceId = allResIds[0] || null;
      }
    }
  }

  if (orders.length === 0) {
    throw new Error('未能解析出任何有效工单，请检查列名映射');
  }

  // 若导入的数据含多种品类，自动生成默认 30 分钟跨品类换线规则
  let changeoverRules: SandboxChangeoverRule[] = [...baseProblem.changeoverRules];
  const catList = Array.from(categories).filter((c) => c && c !== '默认');
  if (catList.length >= 2) {
    const existingKeys = new Set(changeoverRules.map((r) => `${r.fromCategory}->${r.toCategory}`));
    for (const from of catList) {
      for (const to of catList) {
        if (from !== to && !existingKeys.has(`${from}->${to}`)) {
          changeoverRules.push({ resourceId: '0', fromCategory: from, toCategory: to, minutes: 30 });
        }
      }
    }
  }

  const problem: SandboxProblem = {
    scenarioId: 'excel-custom',
    scenarioName: `Excel 自定义排程（${orders.length} 单 / ${totalOps} 工序）`,
    baseStartTime: baseProblem.baseStartTime,
    considerChangeover: catList.length >= 2 || baseProblem.considerChangeover,
    overtimeEnabled: baseProblem.overtimeEnabled ?? false,
    bufferMinutes: baseProblem.bufferMinutes,
    changeoverCostPerHour: baseProblem.changeoverCostPerHour ?? 380,
    delayPenaltyPerOrder: baseProblem.delayPenaltyPerOrder ?? 1000,
    calendar: baseProblem.calendar,
    resources: allResources,
    lockedTasks: [],
    workOrders: orders,
    changeoverRules,
    rushOrderTemplate: baseProblem.rushOrderTemplate,
  };

  return { problem, warnings, importedOrders: orders.length, importedOps: totalOps };
}
