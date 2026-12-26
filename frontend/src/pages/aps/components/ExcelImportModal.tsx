import { useState } from 'react';
import { Alert, Button, Col, Modal, Row, Select, Space, Table, Tag, Upload, message } from 'antd';
import { DownloadOutlined, InboxOutlined, UploadOutlined } from '@ant-design/icons';
import type { SandboxProblem } from '../../../api/apsSandbox';
import {
  buildProblemFromExcel,
  exportProblemToExcel,
  parseExcelFile,
  type ExcelColumnMapping,
  type ParsedExcelSheet,
} from '../../../utils/apsExcel';

interface ExcelImportModalProps {
  open: boolean;
  onClose: () => void;
  baseProblem: SandboxProblem;
  onImported: (problem: SandboxProblem) => void;
}

const REQUIRED_FIELDS: Array<{ key: keyof ExcelColumnMapping; label: string; hint: string }> = [
  { key: 'orderNo', label: '订单号 / 工单号', hint: '相同订单号自动串成多工序' },
  { key: 'productName', label: '产品名称 / 物料', hint: '用于甘特图和派工单展示' },
  { key: 'opName', label: '工序名称', hint: '例如：粗车、注塑、SMT贴片' },
  { key: 'durationHours', label: '工时（小时）', hint: '如 2.5 表示 2.5 小时' },
  { key: 'dueDate', label: '要求交期', hint: '支持 Excel 日期或 2026-12-28 18:00' },
];

const OPTIONAL_FIELDS: Array<{ key: keyof ExcelColumnMapping; label: string; hint: string }> = [
  { key: 'priority', label: '优先级', hint: '特急 / 紧急 / 高 / 普通 / 低' },
  { key: 'resourceName', label: '指定可用设备', hint: '留空则自动分配到全部设备' },
  { key: 'category', label: '换线品类 / 颜色', hint: '用于自动合批减少换线' },
];

export default function ExcelImportModal({ open, onClose, baseProblem, onImported }: ExcelImportModalProps) {
  const [parsed, setParsed] = useState<ParsedExcelSheet | null>(null);
  const [mapping, setMapping] = useState<ExcelColumnMapping | null>(null);
  const [busy, setBusy] = useState(false);

  const reset = () => {
    setParsed(null);
    setMapping(null);
  };

  const handleClose = () => {
    reset();
    onClose();
  };

  const handleFile = async (file: File) => {
    setBusy(true);
    try {
      const sheet = await parseExcelFile(file);
      setParsed(sheet);
      setMapping(sheet.guessedMapping);
      message.success(`已读取 ${sheet.fileName}（${sheet.rows.length} 行），请确认列名映射`);
    } catch (e: any) {
      message.error(e?.message || '解析 Excel 失败');
    } finally {
      setBusy(false);
    }
    return false;
  };

  const handleConfirm = () => {
    if (!parsed || !mapping) return;
    const missing = REQUIRED_FIELDS.filter((f) => !mapping[f.key]);
    if (missing.length > 0) {
      message.warning(`请先选择必填列：${missing.map((m) => m.label).join('、')}`);
      return;
    }
    try {
      const res = buildProblemFromExcel(parsed.rows, mapping, baseProblem);
      if (res.warnings.length > 0) {
        message.warning(`导入成功，含 ${res.warnings.length} 条自动修正提示`);
      } else {
        message.success(`成功导入 ${res.importedOrders} 张工单 / ${res.importedOps} 道工序，正在执行算法对比…`);
      }
      onImported(res.problem);
      handleClose();
    } catch (e: any) {
      message.error(e?.message || '构建排程数据失败');
    }
  };

  const headerOptions = (parsed?.headers || []).map((h) => ({ label: h, value: h }));

  const previewColumns = (parsed?.headers || []).slice(0, 8).map((h) => ({
    title: h,
    dataIndex: h,
    key: h,
    ellipsis: true,
    width: 120,
    render: (v: unknown) => {
      if (v instanceof Date) return v.toLocaleString('zh-CN');
      return String(v ?? '');
    },
  }));

  return (
    <Modal
      open={open}
      onCancel={handleClose}
      width={780}
      title="极简单表 Excel 导入（支持任意 ERP 表头智能映射）"
      footer={
        parsed ? (
          <Space>
            <Button onClick={reset}>重新上传文件</Button>
            <Button onClick={handleClose}>取消</Button>
            <Button type="primary" icon={<UploadOutlined />} onClick={handleConfirm}>
              一键导入并跑算法对比
            </Button>
          </Space>
        ) : (
          <Button onClick={handleClose}>关闭</Button>
        )
      }
    >
      {!parsed ? (
        <Space direction="vertical" size={16} style={{ width: '100%' }}>
          <Alert
            type="info"
            showIcon
            message="无需改表头、无需准备多张基础表"
            description="直接拖入你手头的任意 .xlsx / .xls / .csv 生产计划表，系统会在浏览器本地自动识别 5 个核心列（订单号、产品、工序、工时、交期）。数据不上传服务器存储，纯前端解析。"
          />

          <div
            style={{
              padding: '12px 16px',
              background: '#f8fafc',
              borderRadius: 8,
              border: '1px solid #e2e8f0',
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'space-between',
              flexWrap: 'wrap',
              gap: 10,
            }}
          >
            <span style={{ fontSize: 13, color: '#334155' }}>
              想快速体验？先下载当前剧本表格，改两行交期或工时再拖回来即可。
            </span>
            <Button icon={<DownloadOutlined />} onClick={() => exportProblemToExcel(baseProblem)}>
              下载当前剧本为 Excel
            </Button>
          </div>

          <Upload.Dragger
            accept=".xlsx,.xls,.csv"
            showUploadList={false}
            beforeUpload={handleFile}
            disabled={busy}
            style={{ padding: '24px 0' }}
          >
            <p className="ant-upload-drag-icon">
              <InboxOutlined />
            </p>
            <p className="ant-upload-text">点击或拖拽 Excel / CSV 文件到此处</p>
            <p className="ant-upload-hint">在线沙盘支持最多 40 张工单、160 道工序（私有化部署无限制）</p>
          </Upload.Dragger>
        </Space>
      ) : (
        <Space direction="vertical" size={14} style={{ width: '100%' }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
            <Space>
              <Tag color="blue">{parsed.fileName}</Tag>
              <span style={{ fontSize: 13, color: '#475569' }}>
                共读取 <strong>{parsed.rows.length}</strong> 行，<strong>{parsed.headers.length}</strong> 列（请核对下方自动映射）
              </span>
            </Space>
          </div>

          <div style={{ background: '#f8fafc', padding: 14, borderRadius: 8, border: '1px solid #e2e8f0' }}>
            <div style={{ fontSize: 12, fontWeight: 600, color: '#0f172a', marginBottom: 10 }}>
              必填字段映射（5 项）
            </div>
            <Row gutter={[12, 10]}>
              {REQUIRED_FIELDS.map((f) => (
                <Col xs={24} sm={12} md={8} key={f.key}>
                  <div style={{ fontSize: 12, marginBottom: 4, color: '#334155' }}>
                    <span style={{ color: '#ef4444' }}>* </span>
                    {f.label}
                  </div>
                  <Select
                    style={{ width: '100%' }}
                    placeholder="请选择对应列"
                    value={mapping?.[f.key] || undefined}
                    onChange={(v) => setMapping((prev) => (prev ? { ...prev, [f.key]: v || '' } : prev))}
                    options={headerOptions}
                    allowClear
                  />
                  <div style={{ fontSize: 11, color: '#94a3b8', marginTop: 2 }}>{f.hint}</div>
                </Col>
              ))}
            </Row>

            <div style={{ fontSize: 12, fontWeight: 600, color: '#475569', margin: '14px 0 8px' }}>
              可选增强字段（留空将自动兜底）
            </div>
            <Row gutter={[12, 10]}>
              {OPTIONAL_FIELDS.map((f) => (
                <Col xs={24} sm={12} md={8} key={f.key}>
                  <div style={{ fontSize: 12, marginBottom: 4, color: '#475569' }}>{f.label}</div>
                  <Select
                    style={{ width: '100%' }}
                    placeholder="留空自动处理"
                    value={mapping?.[f.key] || undefined}
                    onChange={(v) => setMapping((prev) => (prev ? { ...prev, [f.key]: v || '' } : prev))}
                    options={headerOptions}
                    allowClear
                  />
                  <div style={{ fontSize: 11, color: '#94a3b8', marginTop: 2 }}>{f.hint}</div>
                </Col>
              ))}
            </Row>
          </div>

          <div>
            <div style={{ fontSize: 12, fontWeight: 600, color: '#475569', marginBottom: 6 }}>
              数据预览（前 5 行）
            </div>
            <Table
              size="small"
              rowKey={(_, i) => String(i)}
              columns={previewColumns}
              dataSource={parsed.rows.slice(0, 5)}
              pagination={false}
              scroll={{ x: 'max-content' }}
            />
          </div>
        </Space>
      )}
    </Modal>
  );
}
