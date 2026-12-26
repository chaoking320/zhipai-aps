import axios from 'axios';

/**
 * 独立于管理后台 client.ts 的免登录公开客户端：
 * - 不携带 Authorization Token
 * - 遇到 401/403 绝不跳转 /login
 */
const publicClient = axios.create({
  baseURL: '/api',
  timeout: 45000,
});

publicClient.interceptors.response.use(
  (res) => {
    const body = res.data;
    if (body && typeof body === 'object' && 'code' in body && body.code !== 200) {
      return Promise.reject(new Error(body.msg || '请求失败'));
    }
    return body;
  },
  (err) => {
    const msg = err?.response?.data?.msg || err?.response?.data?.message || err?.message || '网络异常，请稍后重试';
    return Promise.reject(new Error(msg));
  },
);

export interface ScenarioMeta {
  id: string;
  name: string;
  industry: string;
  badge: string;
  tagline: string;
  description: string;
  highlights: string[];
}

export interface SandboxResource {
  id: string;
  code: string;
  name: string;
  type: string;
  skillIds: string[];
  downtimeStart?: string | null;
  downtimeHours: number;
}

export interface SandboxLockedTask {
  id: string;
  workOrderNo: string;
  productName: string;
  name: string;
  resourceId: string;
  resourceName: string;
  start: string;
  end: string;
  category?: string;
}

export interface SandboxOperation {
  id: string;
  seq: number;
  name: string;
  durationMinutes: number;
  availableResourceIds: string[];
  preferredResourceId?: string | null;
  requiredSkillId?: string | null;
  category?: string;
}

export interface SandboxWorkOrder {
  id: string;
  orderNo: string;
  productName: string;
  quantity: number;
  priority: 'critical' | 'urgent' | 'high' | 'normal' | 'low' | string;
  dueDate: string;
  materialReadyTime?: string | null;
  materialName?: string | null;
  isRush: boolean;
  operations: SandboxOperation[];
}

export interface SandboxChangeoverRule {
  resourceId?: string | null;
  fromCategory: string;
  toCategory: string;
  minutes: number;
}

export interface SandboxCalendar {
  name: string;
  weekdayHours: string;
  weekendWork: boolean;
  weekendHours: string;
}

export interface SandboxProblem {
  scenarioId: string;
  scenarioName: string;
  baseStartTime: string;
  considerChangeover: boolean;
  overtimeEnabled: boolean;
  bufferMinutes: number;
  changeoverCostPerHour: number;
  delayPenaltyPerOrder: number;
  calendar: SandboxCalendar;
  resources: SandboxResource[];
  lockedTasks: SandboxLockedTask[];
  workOrders: SandboxWorkOrder[];
  changeoverRules: SandboxChangeoverRule[];
  rushOrderTemplate?: SandboxWorkOrder | null;
}

export interface SandboxTaskResult {
  id: string;
  workOrderId: string;
  workOrderNo: string;
  productName: string;
  operationId: string;
  seq: number;
  name: string;
  resourceId: string;
  resourceName: string;
  start: string;
  end: string;
  durationHours: number;
  changeoverMinutes: number;
  status: 'scheduled' | 'delayed' | 'locked' | string;
  delayed: boolean;
  critical: boolean;
  isRush: boolean;
  locked: boolean;
  materialReadyTime?: string | null;
  materialName?: string | null;
  materialViolation: boolean;
  priority: string;
  dueDate?: string | null;
  category?: string;
  constraintHits: string[];
}

export interface SandboxLinkResult {
  id: string;
  from: string;
  to: string;
  type: string;
}

export interface ConstraintSummaryItem {
  code: string;
  name: string;
  status: 'pass' | 'warn' | string;
  detail: string;
}

export interface SandboxMetrics {
  orderCount: number;
  taskCount: number;
  lockedTaskCount: number;
  makespanHours: number;
  totalDurationHours: number;
  totalChangeoverMinutes: number;
  changeoverCostYuan: number;
  delayedOrderCount: number;
  materialViolationCount: number;
  onTimeRate: number;
  avgUtilization: number;
  bottleneckResourceName: string;
  bottleneckUtilPct: number;
  solveTimeMs: number;
  score: string;
  engineImpl: string;
  cacheHit: boolean;
  constraintSummary: ConstraintSummaryItem[];
}

export interface ResourceLoadItem {
  resourceId: string;
  code: string;
  name: string;
  busyHours: number;
  taskCount: number;
  changeoverMinutes: number;
  utilizationPct: number;
}

export interface SandboxEngineResult {
  engine: 'greedy' | 'optaplanner' | string;
  tasks: SandboxTaskResult[];
  links: SandboxLinkResult[];
  metrics: SandboxMetrics;
  resourceLoad: ResourceLoadItem[];
}

export interface ImpactedOrderItem {
  orderNo: string;
  productName: string;
  lateHours: number;
  planEnd: string;
}

export interface SandboxCompareResponse {
  baseStartTime: string;
  greedy: SandboxEngineResult;
  optaplanner: SandboxEngineResult;
  makespanSavedPct: number;
  changeoverSavedMinutes: number;
  costSavedYuan: number;
  delayedReduced: number;
  materialViolationsFixed: number;
  cacheHit: boolean;
  headline: string;
  rushImpactSummary?: string | null;
  overtimeSuggestion?: string | null;
  impactedOrders: ImpactedOrderItem[];
}

export interface SandboxScenarioBundle {
  meta: ScenarioMeta;
  problem: SandboxProblem;
  comparison: SandboxCompareResponse;
}

interface ApiResp<T> {
  code: number;
  msg: string;
  data: T;
}

export const apsSandboxApi = {
  async listScenarios(): Promise<ScenarioMeta[]> {
    const res = (await publicClient.get('/aps/public/sandbox/scenarios')) as ApiResp<ScenarioMeta[]>;
    return res.data;
  },

  async getScenarioBundle(id: string): Promise<SandboxScenarioBundle> {
    const res = (await publicClient.get(`/aps/public/sandbox/scenario/${encodeURIComponent(id)}`)) as ApiResp<SandboxScenarioBundle>;
    return res.data;
  },

  async solve(problem: SandboxProblem, engine: 'greedy' | 'optaplanner' = 'optaplanner'): Promise<SandboxEngineResult> {
    const res = (await publicClient.post(`/aps/public/sandbox/solve?engine=${engine}`, problem)) as ApiResp<SandboxEngineResult>;
    return res.data;
  },

  async compare(problem: SandboxProblem): Promise<SandboxCompareResponse> {
    const res = (await publicClient.post('/aps/public/sandbox/compare', problem)) as ApiResp<SandboxCompareResponse>;
    return res.data;
  },

  async getInquiryCaptcha(): Promise<{ captchaId: string; question: string }> {
    const res = (await publicClient.get('/cms/inquiry/captcha')) as ApiResp<{ captchaId: string; question: string }>;
    return res.data;
  },

  async submitInquiry(payload: {
    name: string;
    contact: string;
    company?: string;
    content: string;
    captchaId?: string;
    captchaAnswer?: string;
  }): Promise<string> {
    const res = (await publicClient.post('/cms/inquiry/submit', payload)) as ApiResp<string>;
    return res.data;
  },
};
