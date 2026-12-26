import { Button, Modal, Space, Typography } from 'antd';
import { GithubOutlined, GlobalOutlined } from '@ant-design/icons';

interface SandboxInquiryModalProps {
  open: boolean;
  onClose: () => void;
  scenarioName: string;
  orderCount: number;
}

/**
 * 开源独立版联系与商业增强弹窗（不依赖外部 CMS 接口）。
 */
export default function SandboxInquiryModal({
  open,
  onClose,
  scenarioName,
  orderCount,
}: SandboxInquiryModalProps) {
  return (
    <Modal
      open={open}
      onCancel={onClose}
      title="智排 APS · 开源社区与商业增强支持"
      width={500}
      footer={
        <Space>
          <Button onClick={onClose}>关闭</Button>
          <Button
            type="primary"
            icon={<GithubOutlined />}
            href="https://github.com/chaoking320/zhipai-aps/issues"
            target="_blank"
          >
            提交 GitHub Issue
          </Button>
        </Space>
      }
    >
      <Space direction="vertical" size={12} style={{ width: '100%', fontSize: 13.5, lineHeight: 1.75 }}>
        <Typography.Paragraph style={{ marginBottom: 0 }}>
          当前场景：<strong>{scenarioName}</strong>（共 {orderCount} 张工单）。
        </Typography.Paragraph>
        <Typography.Paragraph style={{ marginBottom: 0 }}>
          如果您是软件公司 / MES / ERP 实施商，或中小制造企业，需要以下<strong>商业增强能力</strong>：
        </Typography.Paragraph>
        <ul style={{ paddingLeft: 18, margin: '0 0 4px' }}>
          <li>双资源 / 多资源联合约束（机台 + 模具/夹具 + 技工技能）</li>
          <li>多级 BOM 低层码（LLC）MRP 联动与动态齐套缺料看板</li>
          <li>MES 扫码报工异常呼叫 → 自动局部锁单重排</li>
          <li>金蝶 / 用友 / 钉钉 / 数据库双向连接器与私有化源码授权</li>
        </ul>
        <Typography.Paragraph style={{ marginBottom: 0 }}>
          欢迎访问作者主页联系交流：
          <a href="https://shanyiai.site/about" target="_blank" rel="noopener noreferrer">
            <GlobalOutlined style={{ marginRight: 4 }} />
            https://shanyiai.site/about
          </a>
        </Typography.Paragraph>
      </Space>
    </Modal>
  );
}
