import { useCallback, useEffect, useMemo, useState } from 'react';
import {
  Alert,
  Badge,
  Button,
  Card,
  Col,
  Collapse,
  DatePicker,
  Input,
  InputNumber,
  Modal,
  Row,
  Segmented,
  Select,
  Space,
  Spin,
  Switch,
  Table,
  Tag,
  Tooltip,
  message,
} from 'antd';
import {
  CheckCircleFilled,
  CodeOutlined,
  CustomerServiceOutlined,
  DeleteOutlined,
  DownloadOutlined,
  ExperimentOutlined,
  FireOutlined,
  PlusOutlined,
  ReloadOutlined,
  RocketOutlined,
  SafetyCertificateOutlined,
  SwapOutlined,
  ThunderboltOutlined,
  UploadOutlined,
  WarningFilled,
} from '@ant-design/icons';
import dayjs from 'dayjs';
import {
  apsSandboxApi,
  type SandboxCompareResponse,
  type SandboxProblem,
  type SandboxWorkOrder,
  type ScenarioMeta,
} from '../../api/apsSandbox';
import { exportScheduleToExcel } from '../../utils/apsExcel';
import SandboxGantt from './components/SandboxGantt';
import ExcelImportModal from './components/ExcelImportModal';
import SandboxInquiryModal from './components/SandboxInquiryModal';

const PRIORITY_OPTIONS = [
  { label: '特急', value: 'critical' },
  { label: '紧急', value: 'urgent' },
  { label: '高', value: 'high' },
  { label: '普通', value: 'normal' },
  { label: '低', value: 'low' },
];

const PRIORITY_COLOR: Record<string, string> = {
  critical: 'red',
  urgent: 'volcano',
  high: 'orange',
  normal: 'blue',
  low: 'default',
};

function deltaTag(diff: number, unit: string, lowerIsBetter: boolean) {
  if (Math.abs(diff) < 0.05) return null;
  const good = lowerIsBetter ? diff < 0 : diff > 0;
  const sign = diff > 0 ? '+' : '';
  return (
    <Tag
      color={good ? 'success' : 'warning'}
      style={{ marginLeft: 6, fontSize: 11, lineHeight: '18px', padding: '0 5px' }}
    >
      {sign}
      {Number.isInteger(diff) ? diff : diff.toFixed(1)}
      {unit}
    </Tag>
  );
}

export default function ApsSandbox() {
  const [scenarios, setScenarios] = useState<ScenarioMeta[]>([]);
  const [activeScenarioId, setActiveScenarioId] = useState<string>('cnc-machining');
  const [activeMeta, setActiveMeta] = useState<ScenarioMeta | null>(null);
  const [problem, setProblem] = useState<SandboxProblem | null>(null);
  const [comparison, setComparison] = useState<SandboxCompareResponse | null>(null);
  const [activeEngine, setActiveEngine] = useState<'optaplanner' | 'greedy'>('optaplanner');
  const [loading, setLoading] = useState<boolean>(true);
  const [solving, setSolving] = useState<boolean>(false);

  const [excelOpen, setExcelOpen] = useState(false);
  const [inquiryOpen, setInquiryOpen] = useState(false);
  const [openSourceOpen, setOpenSourceOpen] = useState(false);
  const [telemetryOpen, setTelemetryOpen] = useState(false);
  const [ordersDirty, setOrdersDirty] = useState(false);

  const runCompare = useCallback(async (nextProblem: SandboxProblem, silentToast = false) => {
    setSolving(true);
    try {
      const cmp = await apsSandboxApi.compare(nextProblem);
      setComparison(cmp);
      setOrdersDirty(false);
      if (!silentToast) {
        message.success(cmp.cacheHit ? '已命中服务端真实求解缓存（0 CPU 秒返）' : '后端 OptaPlanner (Bavet) 实算完成');
      }
    } catch (e: any) {
      message.error(e?.message || '排程计算失败');
    } finally {
      setSolving(false);
    }
  }, []);

  const loadScenario = useCallback(async (scenarioId: string) => {
    setLoading(true);
    try {
      const bundle = await apsSandboxApi.getScenarioBundle(scenarioId);
      setActiveScenarioId(bundle.meta.id);
      setActiveMeta(bundle.meta);
      setProblem(bundle.problem);
      setComparison(bundle.comparison);
      setActiveEngine('optaplanner');
      setOrdersDirty(false);
    } catch (e: any) {
      message.error(e?.message || '加载行业剧本失败');
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    apsSandboxApi
      .listScenarios()
      .then((list) => setScenarios(list))
      .catch(() => {});
    // 默认首屏展示旗舰高密度「精密机加工厂 CNC（7台机台 × 48道工序 + 4在制锁单 + 3 PO到货卡点）」
    loadScenario('cnc-machining');
  }, [loadScenario]);

  const currentResult = useMemo(() => {
    if (!comparison) return null;
    return activeEngine === 'optaplanner' ? comparison.optaplanner : comparison.greedy;
  }, [comparison, activeEngine]);

  const hasRushOrder = useMemo(() => !!problem?.workOrders.some((w) => w.isRush), [problem]);

  const handleToggleRushOrder = async () => {
    if (!problem) return;
    let nextOrders: SandboxWorkOrder[];
    if (hasRushOrder) {
      nextOrders = problem.workOrders.filter((w) => !w.isRush);
    } else if (problem.rushOrderTemplate) {
      nextOrders = [problem.rushOrderTemplate, ...problem.workOrders];
    } else {
      const resIds = problem.resources.map((r) => r.id);
      const due = dayjs(problem.baseStartTime).add(20, 'hour').format('YYYY-MM-DDTHH:mm:ss');
      nextOrders = [
        {
          id: `WO-RUSH-${Date.now().toString().slice(-4)}`,
          orderNo: `WO-RUSH-${Date.now().toString().slice(-4)}`,
          productName: 'VIP 客户临时加急单',
          quantity: 100,
          priority: 'critical',
          dueDate: due,
          isRush: true,
          operations: [
            {
              id: `OP-RUSH-${Date.now().toString().slice(-4)}`,
              seq: 10,
              name: '加急加工',
              durationMinutes: 120,
              availableResourceIds: resIds,
              preferredResourceId: resIds[0] || null,
              requiredSkillId: null,
              category: problem.workOrders[0]?.operations[0]?.category || '默认',
            },
          ],
        },
        ...problem.workOrders,
      ];
    }
    const nextProblem: SandboxProblem = { ...problem, workOrders: nextOrders };
    setProblem(nextProblem);
    setActiveEngine('optaplanner');
    await runCompare(nextProblem, true);
    message.info(hasRushOrder ? '已撤回急单并由后端重排' : '已插入 VIP 急单，已生成交期波及清单');
  };

  const handleToggleOvertime = async (checked?: boolean) => {
    if (!problem) return;
    const nextVal = checked !== undefined ? checked : !problem.overtimeEnabled;
    const nextProblem: SandboxProblem = { ...problem, overtimeEnabled: nextVal };
    setProblem(nextProblem);
    setActiveEngine('optaplanner');
    await runCompare(nextProblem, true);
    message.info(nextVal ? '已开启加班救火（晚班至 21:00 + 周六上午），后端已重排' : '已切回标准工作日历');
  };

  const handleToggleDowntime = async (resourceId: string) => {
    if (!problem) return;
    const target = problem.resources.find((r) => r.id === resourceId);
    if (!target) return;
    const turningOn = !(target.downtimeHours > 0);
    const downStart = dayjs(problem.baseStartTime).add(2, 'hour').format('YYYY-MM-DDTHH:mm:ss');
    const nextResources = problem.resources.map((r) =>
      r.id === resourceId
        ? { ...r, downtimeStart: turningOn ? downStart : null, downtimeHours: turningOn ? 4 : 0 }
        : r,
    );
    const nextProblem: SandboxProblem = { ...problem, resources: nextResources };
    setProblem(nextProblem);
    await runCompare(nextProblem, true);
    message.info(turningOn ? `已模拟「${target.name}」停机 4 小时，后端自动绕行重排` : `已恢复「${target.name}」运行并重排`);
  };

  const handleToggleChangeover = async (checked: boolean) => {
    if (!problem) return;
    const nextProblem: SandboxProblem = { ...problem, considerChangeover: checked };
    setProblem(nextProblem);
    await runCompare(nextProblem, true);
  };

  const updateOrderField = (orderId: string, patch: Partial<SandboxWorkOrder>) => {
    if (!problem) return;
    setProblem({
      ...problem,
      workOrders: problem.workOrders.map((wo) => (wo.id === orderId ? { ...wo, ...patch } : wo)),
    });
    setOrdersDirty(true);
  };

  const updateFirstOpDuration = (orderId: string, hours: number) => {
    if (!problem || !Number.isFinite(hours) || hours <= 0) return;
    const mins = Math.max(15, Math.round(hours * 60));
    setProblem({
      ...problem,
      workOrders: problem.workOrders.map((wo) =>
        wo.id === orderId
          ? { ...wo, operations: wo.operations.map((op, idx) => (idx === 0 ? { ...op, durationMinutes: mins } : op)) }
          : wo,
      ),
    });
    setOrdersDirty(true);
  };

  const deleteOrder = (orderId: string) => {
    if (!problem) return;
    if (problem.workOrders.length <= 1) {
      message.warning('至少保留 1 张待排工单');
      return;
    }
    setProblem({ ...problem, workOrders: problem.workOrders.filter((wo) => wo.id !== orderId) });
    setOrdersDirty(true);
  };

  const addSimpleOrder = () => {
    if (!problem) return;
    if (problem.workOrders.length >= 40) {
      message.warning('在线沙盘最多支持 40 张工单');
      return;
    }
    const seqNum = problem.workOrders.length + 1;
    const orderNo = `WO-NEW-${String(seqNum).padStart(2, '0')}`;
    const resIds = problem.resources.map((r) => r.id);
    const defaultCat = problem.workOrders[0]?.operations[0]?.category || '默认';
    const due = dayjs(problem.baseStartTime).add(30, 'hour').format('YYYY-MM-DDTHH:mm:ss');
    setProblem({
      ...problem,
      workOrders: [
        ...problem.workOrders,
        {
          id: orderNo,
          orderNo,
          productName: '自定义试排订单',
          quantity: 100,
          priority: 'high',
          dueDate: due,
          isRush: false,
          operations: [
            {
              id: `${orderNo}-OP1`,
              seq: 10,
              name: '主工序加工',
              durationMinutes: 120,
              availableResourceIds: resIds,
              preferredResourceId: resIds[0] || null,
              requiredSkillId: null,
              category: defaultCat,
            },
          ],
        },
      ],
    });
    setOrdersDirty(true);
  };

  const orderColumns = [
    {
      title: '工单号',
      dataIndex: 'orderNo',
      width: 120,
      render: (val: string, record: SandboxWorkOrder) => (
        <Space size={4}>
          <span style={{ fontWeight: 600 }}>{val}</span>
          {record.isRush && <Tag color="red" style={{ margin: 0 }}>急</Tag>}
        </Space>
      ),
    },
    {
      title: '产品名称',
      dataIndex: 'productName',
      width: 170,
      render: (val: string, record: SandboxWorkOrder) => (
        <Input size="small" value={val} onChange={(e) => updateOrderField(record.id, { productName: e.target.value })} />
      ),
    },
    {
      title: '优先级',
      dataIndex: 'priority',
      width: 96,
      render: (val: string, record: SandboxWorkOrder) => (
        <Select
          size="small"
          value={val}
          style={{ width: 84 }}
          options={PRIORITY_OPTIONS}
          onChange={(v) => updateOrderField(record.id, { priority: v })}
        />
      ),
    },
    {
      title: 'PO 物料齐套',
      width: 165,
      render: (_: unknown, record: SandboxWorkOrder) =>
        record.materialReadyTime ? (
          <Tooltip title={record.materialName || '采购在途物料'}>
            <Tag color="cyan" style={{ margin: 0 }}>
              {dayjs(record.materialReadyTime).format('MM/DD HH:mm')} 到厂
            </Tag>
          </Tooltip>
        ) : (
          <Tag color="success" style={{ margin: 0 }}>已齐套</Tag>
        ),
    },
    {
      title: '首工序工时(h)',
      width: 175,
      render: (_: unknown, record: SandboxWorkOrder) => {
        const op0 = record.operations[0];
        const totalH = (record.operations.reduce((s, o) => s + o.durationMinutes, 0) / 60).toFixed(1);
        return (
          <Space size={6}>
            <InputNumber
              size="small"
              min={0.5}
              max={24}
              step={0.5}
              style={{ width: 68 }}
              value={op0 ? Number((op0.durationMinutes / 60).toFixed(2)) : 1}
              onChange={(v) => v && updateFirstOpDuration(record.id, Number(v))}
            />
            <span style={{ fontSize: 12, color: '#64748b' }}>
              {record.operations.length}道/{totalH}h
            </span>
          </Space>
        );
      },
    },
    {
      title: '品类',
      width: 92,
      render: (_: unknown, record: SandboxWorkOrder) => (
        <Tag color={PRIORITY_COLOR[record.priority] || 'blue'} style={{ margin: 0 }}>
          {record.operations[0]?.category || '默认'}
        </Tag>
      ),
    },
    {
      title: '要求交期',
      dataIndex: 'dueDate',
      width: 180,
      render: (val: string, record: SandboxWorkOrder) => (
        <DatePicker
          size="small"
          showTime={{ format: 'HH:mm' }}
          format="YYYY-MM-DD HH:mm"
          allowClear={false}
          value={dayjs(val)}
          onChange={(d) => d && updateOrderField(record.id, { dueDate: d.format('YYYY-MM-DDTHH:mm:ss') })}
        />
      ),
    },
    {
      title: '操作',
      width: 60,
      render: (_: unknown, record: SandboxWorkOrder) => (
        <Button size="small" type="text" danger icon={<DeleteOutlined />} onClick={() => deleteOrder(record.id)} />
      ),
    },
  ];

  const optaM = comparison?.optaplanner.metrics;
  const greedyM = comparison?.greedy.metrics;
  const activeM = currentResult?.metrics;

  return (
    <div style={{ minHeight: '100vh', background: '#f1f5f9', color: '#0f172a' }}>
      {/* 顶部深色工业品牌栏 */}
      <header
        style={{
          background: 'linear-gradient(135deg, #0f172a 0%, #1e293b 100%)',
          color: '#f8fafc',
          borderBottom: '1px solid rgba(148,163,184,0.2)',
          position: 'sticky',
          top: 0,
          zIndex: 40,
        }}
      >
        <div
          style={{
            maxWidth: 1480,
            margin: '0 auto',
            padding: '10px 20px',
            display: 'flex',
            flexWrap: 'wrap',
            alignItems: 'center',
            justifyContent: 'space-between',
            gap: 12,
          }}
        >
          <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
            <div
              style={{
                width: 34,
                height: 34,
                borderRadius: 9,
                background: 'linear-gradient(135deg, #2563eb 0%, #06b6d4 100%)',
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                fontWeight: 800,
                fontSize: 15,
                boxShadow: '0 2px 10px rgba(37,99,235,0.45)',
              }}
            >
              排
            </div>
            <div>
              <div style={{ fontSize: 16, fontWeight: 700, letterSpacing: 0.3, lineHeight: 1.2 }}>
                智排 APS <span style={{ fontWeight: 400, color: '#94a3b8', fontSize: 13 }}>· 工业级在线排程沙盘</span>
              </div>
              <div style={{ fontSize: 11, color: '#94a3b8' }}>
                真后端 OptaPlanner (Bavet) 求解 · 免登录即开即玩
              </div>
            </div>
          </div>

          <Space wrap size={8}>
            <Button
              size="small"
              icon={<SafetyCertificateOutlined />}
              onClick={() => setTelemetryOpen(true)}
              style={{ background: 'rgba(16,185,129,0.18)', color: '#6ee7b7', borderColor: 'rgba(16,185,129,0.45)' }}
            >
              {comparison?.cacheHit ? '后端实算·缓存秒返' : '后端 OptaPlanner 实算明细'}
            </Button>
            <Button
              size="small"
              icon={<UploadOutlined />}
              onClick={() => setExcelOpen(true)}
              style={{ background: 'rgba(255,255,255,0.08)', color: '#fff', borderColor: 'rgba(255,255,255,0.2)' }}
            >
              Excel 导入试排
            </Button>
            <Button
              size="small"
              icon={<DownloadOutlined />}
              disabled={!currentResult || !problem}
              onClick={() => problem && currentResult && exportScheduleToExcel(problem, currentResult)}
              style={{ background: 'rgba(255,255,255,0.08)', color: '#fff', borderColor: 'rgba(255,255,255,0.2)' }}
            >
              导出派工表
            </Button>
            <Button
              size="small"
              icon={<CodeOutlined />}
              onClick={() => setOpenSourceOpen(true)}
              style={{ background: 'rgba(255,255,255,0.08)', color: '#fff', borderColor: 'rgba(255,255,255,0.2)' }}
            >
              开源与部署
            </Button>
            <Button
              size="small"
              type="primary"
              icon={<CustomerServiceOutlined />}
              onClick={() => setInquiryOpen(true)}
              style={{ background: '#2563eb', borderColor: '#2563eb' }}
            >
              预约工厂诊断
            </Button>
          </Space>
        </div>
      </header>

      <main style={{ maxWidth: 1480, margin: '0 auto', padding: '14px 20px 40px' }}>
        {loading || !problem || !comparison ? (
          <div style={{ height: '65vh', display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center', gap: 14 }}>
            <Spin size="large" />
            <div style={{ color: '#475569', fontSize: 14 }}>正在由后端 OptaPlanner (Bavet) 构建工作日排程模型并求解…</div>
          </div>
        ) : (
          <Space direction="vertical" size={12} style={{ width: '100%' }}>
            {/* 1. 行业剧本一键切换卡片 */}
            <Row gutter={[12, 12]}>
              {(scenarios.length > 0 ? scenarios : activeMeta ? [activeMeta] : []).map((sc) => {
                const selected = problem.scenarioId === sc.id;
                return (
                  <Col xs={24} md={8} key={sc.id}>
                    <div
                      onClick={() => loadScenario(sc.id)}
                      style={{
                        cursor: 'pointer',
                        background: selected ? '#fff' : 'rgba(255,255,255,0.75)',
                        borderRadius: 12,
                        padding: '11px 14px',
                        border: selected ? '2px solid #2563eb' : '1px solid #e2e8f0',
                        boxShadow: selected ? '0 4px 16px rgba(37,99,235,0.12)' : 'none',
                        transition: 'all .18s',
                        height: '100%',
                      }}
                    >
                      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8 }}>
                        <span style={{ fontWeight: 700, fontSize: 14, color: '#0f172a' }}>
                          {sc.name} <span style={{ fontWeight: 400, color: '#64748b', fontSize: 12 }}>· {sc.industry}</span>
                        </span>
                        <Tag color={selected ? 'blue' : 'default'} style={{ margin: 0, fontSize: 11 }}>
                          {sc.badge}
                        </Tag>
                      </div>
                      <div style={{ fontSize: 12, color: '#475569', marginTop: 5 }}>{sc.tagline}</div>
                    </div>
                  </Col>
                );
              })}
            </Row>

            {/* 2. 3 步亲测 APS 核心价值挑战条 */}
            <div
              style={{
                background: '#0f172a',
                color: '#f8fafc',
                borderRadius: 12,
                padding: '10px 16px',
                display: 'flex',
                flexWrap: 'wrap',
                alignItems: 'center',
                justifyContent: 'space-between',
                gap: 10,
              }}
            >
              <Space wrap size={10}>
                <Tag color="gold" style={{ margin: 0, fontWeight: 700 }}>3 步亲测价值</Tag>
                <Button
                  size="small"
                  type={activeEngine === 'greedy' ? 'primary' : 'default'}
                  danger={activeEngine === 'greedy'}
                  onClick={() => setActiveEngine('greedy')}
                  style={activeEngine === 'greedy' ? undefined : { background: 'rgba(255,255,255,0.08)', color: '#e2e8f0', borderColor: 'rgba(255,255,255,0.2)' }}
                >
                  ① 看传统排产翻车态
                </Button>
                <Button
                  size="small"
                  type={activeEngine === 'optaplanner' ? 'primary' : 'default'}
                  onClick={() => setActiveEngine('optaplanner')}
                  style={activeEngine === 'optaplanner' ? { background: '#10b981', borderColor: '#10b981' } : { background: 'rgba(255,255,255,0.08)', color: '#e2e8f0', borderColor: 'rgba(255,255,255,0.2)' }}
                >
                  ② 切 OptaPlanner 真解
                </Button>
                <Button
                  size="small"
                  loading={solving}
                  onClick={handleToggleRushOrder}
                  type={hasRushOrder ? 'primary' : 'default'}
                  danger={hasRushOrder}
                  icon={<FireOutlined />}
                  style={hasRushOrder ? undefined : { background: 'rgba(239,68,68,0.2)', color: '#fca5a5', borderColor: 'rgba(239,68,68,0.45)' }}
                >
                  {hasRushOrder ? '撤回 VIP 急单' : '③ 模拟老板插 VIP 急单'}
                </Button>
                <Button
                  size="small"
                  loading={solving}
                  onClick={() => handleToggleOvertime()}
                  icon={<ThunderboltOutlined />}
                  style={
                    problem.overtimeEnabled
                      ? { background: '#f59e0b', color: '#0f172a', borderColor: '#f59e0b', fontWeight: 600 }
                      : { background: 'rgba(245,158,11,0.18)', color: '#fcd34d', borderColor: 'rgba(245,158,11,0.45)' }
                  }
                >
                  {problem.overtimeEnabled ? '已开启加班救火（点击关闭）' : '开启加班救火 (+晚班/周六)'}
                </Button>
              </Space>
              <span style={{ fontSize: 11.5, color: '#94a3b8' }}>
                工作日基准：{dayjs(problem.baseStartTime).format('YYYY-MM-DD HH:mm')}
                {problem.overtimeEnabled ? '（含加班）' : ''}
              </span>
            </div>

            {/* 3. 算法 PK 战报条 + 急单波及 / 加班建议 */}
            <div
              style={{
                background: activeEngine === 'greedy'
                  ? 'linear-gradient(135deg, #fef2f2 0%, #fff7ed 100%)'
                  : 'linear-gradient(135deg, #eff6ff 0%, #f0fdfa 100%)',
                border: `1px solid ${activeEngine === 'greedy' ? '#fecaca' : '#bfdbfe'}`,
                borderRadius: 12,
                padding: '11px 16px',
                display: 'flex',
                flexWrap: 'wrap',
                alignItems: 'center',
                justifyContent: 'space-between',
                gap: 10,
              }}
            >
              <Space align="start" size={10}>
                <RocketOutlined style={{ fontSize: 20, color: activeEngine === 'greedy' ? '#dc2626' : '#2563eb', marginTop: 2 }} />
                <div>
                  <div style={{ fontSize: 14, fontWeight: 700, color: activeEngine === 'greedy' ? '#991b1b' : '#1e3a8a' }}>
                    {activeEngine === 'greedy'
                      ? `当前为「传统人工 / Excel 排队」视图：暴露 ${greedyM?.materialViolationCount ?? 0} 处缺料虚排、${greedyM?.delayedOrderCount ?? 0} 张超期、换线浪费约 ¥${greedyM?.changeoverCostYuan ?? 0}`
                      : comparison.headline}
                  </div>
                  <div style={{ fontSize: 12, color: '#475569', marginTop: 2 }}>
                    含 <strong>{optaM?.lockedTaskCount ?? 0}</strong> 道在制锁定 WIP + <strong>{optaM?.taskCount ?? 0}</strong> 道已排工序
                    {optaM?.bottleneckResourceName && optaM.bottleneckResourceName !== '-' && (
                      <> · 瓶颈设备：<strong>{optaM.bottleneckResourceName}</strong> ({optaM.bottleneckUtilPct.toFixed(0)}%)</>
                    )}
                  </div>
                </div>
              </Space>
              <Space wrap size={6} style={{ cursor: 'pointer' }} onClick={() => setTelemetryOpen(true)}>
                <Tag color="green" style={{ margin: 0 }}>{optaM?.engineImpl}</Tag>
                <Tag color="blue" style={{ margin: 0 }}>{optaM?.score}</Tag>
                <Tag color={comparison.cacheHit ? 'cyan' : 'purple'} style={{ margin: 0 }}>
                  {comparison.cacheHit ? 'LRU缓存命中' : `实时求解 ${optaM?.solveTimeMs}ms`}
                </Tag>
              </Space>
            </div>

            {comparison.rushImpactSummary && (
              <Alert
                type="error"
                showIcon
                icon={<FireOutlined />}
                message="What-if VIP 急单波及清单（老板问「插单会坑谁？」）"
                description={
                  <div>
                    <div style={{ marginBottom: comparison.impactedOrders?.length ? 6 : 0 }}>
                      {comparison.rushImpactSummary}
                    </div>
                    {comparison.impactedOrders?.length > 0 && (
                      <Space wrap size={6}>
                        {comparison.impactedOrders.slice(0, 6).map((io) => (
                          <Tag key={io.orderNo} color="volcano" style={{ margin: 0 }}>
                            {io.orderNo} {io.productName}（预计晚 {io.lateHours}h / {io.planEnd}）
                          </Tag>
                        ))}
                      </Space>
                    )}
                  </div>
                }
                action={
                  !problem.overtimeEnabled ? (
                    <Button size="small" type="primary" onClick={() => handleToggleOvertime(true)}>
                      试算开启加班救火
                    </Button>
                  ) : undefined
                }
                style={{ borderRadius: 10 }}
              />
            )}

            {!comparison.rushImpactSummary && comparison.overtimeSuggestion && activeEngine === 'optaplanner' && (
              <Alert
                type="warning"
                showIcon
                message={comparison.overtimeSuggestion}
                action={
                  <Button size="small" type="primary" onClick={() => handleToggleOvertime(true)}>
                    一键加班救火
                  </Button>
                }
                style={{ borderRadius: 10 }}
              />
            )}

            {/* 4. 升级版业务收益 KPI 条 */}
            <Row gutter={[10, 10]}>
              <Col xs={12} sm={8} lg={4} style={{ flex: '1 1 190px' }}>
                <Card size="small" style={{ borderRadius: 10 }}>
                  <div style={{ fontSize: 12, color: '#64748b' }}>准交率 / 超期单</div>
                  <div style={{ fontSize: 20, fontWeight: 700, color: (activeM?.onTimeRate ?? 0) >= 85 ? '#059669' : '#dc2626' }}>
                    {activeM?.onTimeRate.toFixed(1)}%
                    {activeEngine === 'optaplanner' && optaM && greedyM && deltaTag(optaM.onTimeRate - greedyM.onTimeRate, '%', false)}
                  </div>
                  <div style={{ fontSize: 11, color: '#94a3b8' }}>
                    超期 {activeM?.delayedOrderCount}/{activeM?.orderCount} 单（传统 {greedyM?.delayedOrderCount} 单）
                  </div>
                </Card>
              </Col>
              <Col xs={12} sm={8} lg={4} style={{ flex: '1 1 190px' }}>
                <Card size="small" style={{ borderRadius: 10 }}>
                  <div style={{ fontSize: 12, color: '#64748b' }}>齐套防呆（防停工待料）</div>
                  <div style={{ fontSize: 20, fontWeight: 700, color: (activeM?.materialViolationCount ?? 0) > 0 ? '#dc2626' : '#059669' }}>
                    {(activeM?.materialViolationCount ?? 0) > 0 ? `${activeM?.materialViolationCount} 单虚排` : '0 缺料'}
                    {activeEngine === 'optaplanner' && comparison.materialViolationsFixed > 0 && (
                      <Tag color="success" style={{ marginLeft: 6, fontSize: 11, lineHeight: '18px', padding: '0 5px' }}>
                        已拦截{comparison.materialViolationsFixed}单
                      </Tag>
                    )}
                  </div>
                  <div style={{ fontSize: 11, color: '#94a3b8' }}>
                    传统排产忽略 PO 到货：{greedyM?.materialViolationCount} 处冲突
                  </div>
                </Card>
              </Col>
              <Col xs={12} sm={8} lg={4} style={{ flex: '1 1 190px' }}>
                <Card size="small" style={{ borderRadius: 10 }}>
                  <div style={{ fontSize: 12, color: '#64748b' }}>换线损耗 &amp; 成本账</div>
                  <div style={{ fontSize: 20, fontWeight: 700, color: '#ea580c' }}>
                    ¥{activeM?.changeoverCostYuan ?? 0}
                    {activeEngine === 'optaplanner' && comparison.costSavedYuan > 0 && (
                      <Tag color="success" style={{ marginLeft: 6, fontSize: 11, lineHeight: '18px', padding: '0 5px' }}>
                        省¥{comparison.costSavedYuan}
                      </Tag>
                    )}
                  </div>
                  <div style={{ fontSize: 11, color: '#94a3b8' }}>
                    换线 {activeM?.totalChangeoverMinutes}min（传统 {greedyM?.totalChangeoverMinutes}min）
                  </div>
                </Card>
              </Col>
              <Col xs={12} sm={8} lg={4} style={{ flex: '1 1 190px' }}>
                <Card size="small" style={{ borderRadius: 10 }}>
                  <div style={{ fontSize: 12, color: '#64748b' }}>总完工跨度 / 瓶颈</div>
                  <div style={{ fontSize: 20, fontWeight: 700, color: '#0f172a' }}>
                    {activeM?.makespanHours}h
                    {activeEngine === 'optaplanner' && optaM && greedyM && deltaTag(optaM.makespanHours - greedyM.makespanHours, 'h', true)}
                  </div>
                  <div style={{ fontSize: 11, color: '#94a3b8', whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis' }}>
                    瓶颈：{activeM?.bottleneckResourceName} ({activeM?.bottleneckUtilPct.toFixed(0)}%)
                  </div>
                </Card>
              </Col>
              <Col xs={12} sm={8} lg={4} style={{ flex: '1 1 190px' }}>
                <Card
                  size="small"
                  hoverable
                  onClick={() => setTelemetryOpen(true)}
                  style={{ borderRadius: 10, borderColor: '#bae6fd' }}
                >
                  <div style={{ fontSize: 12, color: '#0369a1' }}>真后端求解凭证（点击查看）</div>
                  <div style={{ fontSize: 18, fontWeight: 700, color: '#0c4a6e' }}>
                    <Badge status="processing" color="#10b981" /> {comparison.cacheHit ? '缓存秒返' : `${optaM?.solveTimeMs}ms 实算`}
                  </div>
                  <div style={{ fontSize: 11, color: '#64748b' }}>
                    {optaM?.score} · 6硬4软校验
                  </div>
                </Card>
              </Col>
            </Row>

            {/* 5. 控制台工具栏 */}
            <div
              style={{
                background: '#fff',
                borderRadius: 10,
                padding: '9px 14px',
                border: '1px solid #e2e8f0',
                display: 'flex',
                flexWrap: 'wrap',
                alignItems: 'center',
                justifyContent: 'space-between',
                gap: 10,
              }}
            >
              <Space wrap size={10}>
                <Segmented
                  value={activeEngine}
                  onChange={(v) => setActiveEngine(v as 'optaplanner' | 'greedy')}
                  options={[
                    { label: 'OptaPlanner 智能优化（推荐）', value: 'optaplanner', icon: <ThunderboltOutlined /> },
                    { label: '传统人工 / Excel 排队', value: 'greedy', icon: <SwapOutlined /> },
                  ]}
                />
                <Button type="primary" icon={<ExperimentOutlined />} loading={solving} onClick={() => runCompare(problem)}>
                  重新求解对比
                </Button>
              </Space>

              <Space wrap size={12}>
                <Tooltip title="开启后将把品类切换/洗机/换模时间计入工时，并触发智能合批">
                  <Space size={6} style={{ fontSize: 13 }}>
                    <span style={{ color: '#475569' }}>换线矩阵优化</span>
                    <Switch checked={problem.considerChangeover} onChange={handleToggleChangeover} loading={solving} />
                  </Space>
                </Tooltip>
                <Button icon={<ReloadOutlined />} onClick={() => loadScenario(activeScenarioId)}>
                  重置今日剧本
                </Button>
              </Space>
            </div>

            {/* 6. 高密度交互式甘特图 */}
            {currentResult && (
              <SandboxGantt
                baseStartTime={problem.baseStartTime}
                resources={problem.resources}
                engineResult={currentResult}
                onToggleDowntime={handleToggleDowntime}
                loading={solving}
              />
            )}

            {/* 7. 可折叠轻量工单编辑面板 */}
            <Collapse
              defaultActiveKey={[]}
              items={[
                {
                  key: 'orders',
                  label: (
                    <Space>
                      <span style={{ fontWeight: 600 }}>
                        查看 / 微调待排工单（共 {problem.workOrders.length} 张 · {optaM?.taskCount ?? 0} 道待排工序）
                      </span>
                      {ordersDirty && <Tag color="warning">有未重排修改</Tag>}
                    </Space>
                  ),
                  extra: (
                    <Space onClick={(e) => e.stopPropagation()}>
                      <Button size="small" icon={<PlusOutlined />} onClick={addSimpleOrder}>
                        新增试排工单
                      </Button>
                      <Button size="small" type="primary" loading={solving} onClick={() => runCompare(problem)}>
                        按修改重新排程
                      </Button>
                    </Space>
                  ),
                  children: (
                    <Table
                      size="small"
                      rowKey="id"
                      columns={orderColumns}
                      dataSource={problem.workOrders}
                      pagination={{ pageSize: 10 }}
                      scroll={{ x: 'max-content' }}
                    />
                  ),
                },
              ]}
            />
          </Space>
        )}
      </main>

      {/* 后端 OptaPlanner 实算遥测 & 10 条约束校验弹窗 */}
      <Modal
        open={telemetryOpen}
        onCancel={() => setTelemetryOpen(false)}
        title="后端 OptaPlanner 实算遥测 & 约束校验报告"
        width={680}
        footer={<Button type="primary" onClick={() => setTelemetryOpen(false)}>关闭</Button>}
      >
        {optaM && (
          <Space direction="vertical" size={12} style={{ width: '100%' }}>
            <Alert
              type="success"
              showIcon
              message={`真实后端求解引擎：${optaM.engineImpl}（非前端模拟动画）`}
              description={`评分：${optaM.score} ｜ 实算耗时：${optaM.solveTimeMs}ms ｜ 当前状态：${
                comparison?.cacheHit
                  ? '命中服务端 SHA-256 问题哈希 LRU 缓存（0 CPU 瞬时返回真实历史解）'
                  : '本次请求由服务端串行求解池实时计算完成'
              }`}
            />
            <Table
              size="small"
              pagination={false}
              rowKey="code"
              dataSource={optaM.constraintSummary || []}
              columns={[
                { title: '编号', dataIndex: 'code', width: 92, render: (v: string) => <Tag>{v}</Tag> },
                { title: '约束 / 目标', dataIndex: 'name', width: 160, render: (v: string) => <strong>{v}</strong> },
                {
                  title: '状态',
                  dataIndex: 'status',
                  width: 80,
                  render: (s: string) =>
                    s === 'pass' ? (
                      <Tag icon={<CheckCircleFilled />} color="success">满足</Tag>
                    ) : (
                      <Tag icon={<WarningFilled />} color="warning">提示</Tag>
                    ),
                },
                { title: '明细说明', dataIndex: 'detail' },
              ]}
            />
          </Space>
        )}
      </Modal>

      {problem && (
        <ExcelImportModal
          open={excelOpen}
          onClose={() => setExcelOpen(false)}
          baseProblem={problem}
          onImported={(imported) => {
            setProblem(imported);
            setActiveEngine('optaplanner');
            runCompare(imported);
          }}
        />
      )}

      <SandboxInquiryModal
        open={inquiryOpen}
        onClose={() => setInquiryOpen(false)}
        scenarioName={problem?.scenarioName || '在线排程沙盘'}
        orderCount={problem?.workOrders.length || 0}
      />

      <Modal
        open={openSourceOpen}
        onCancel={() => setOpenSourceOpen(false)}
        title="智排 APS · Open-Core 开源与商业部署"
        footer={
          <Space>
            <Button onClick={() => setOpenSourceOpen(false)}>关闭</Button>
            <Button
              type="primary"
              onClick={() => {
                setOpenSourceOpen(false);
                setInquiryOpen(true);
              }}
            >
              预约企业对接演示
            </Button>
          </Space>
        }
      >
        <Space direction="vertical" size={12} style={{ width: '100%', fontSize: 13, lineHeight: 1.7 }}>
          <div>
            <strong>架构真相（低内存服务器也能真跑 OptaPlanner）：</strong> 本沙盘使用纯 Java <strong>Bavet 约束流引擎</strong>（零 Drools 编译内存开销）+ <strong>串行 Semaphore(1)</strong> 防并发打爆 + <strong>SHA-256 问题哈希 LRU 缓存</strong>，保证中小内存服务器依然稳定输出 100% 真实的后端优化解。
          </div>
          <div>
            <strong>商业增强版 / 私有化交付：</strong>
            <ul style={{ paddingLeft: 18, margin: '4px 0' }}>
              <li>支持万级工序、多厂区联合排程与模具/夹具/技工双资源约束</li>
              <li>对接企业 BOM 与采购在途 PO，实现时间轴动态物料齐套</li>
              <li>MES 扫码报工异常呼叫 → 自动触发局部锁单重排</li>
              <li>内置 REST / JDBC / 钉钉连接器，无缝对接金蝶、用友等 ERP</li>
            </ul>
          </div>
        </Space>
      </Modal>
    </div>
  );
}
