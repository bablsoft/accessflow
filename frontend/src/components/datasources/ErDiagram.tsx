import { useCallback, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  Background,
  Controls,
  Handle,
  Position,
  ReactFlow,
  useReactFlow,
  type Node,
  type NodeProps,
  type NodeTypes,
} from '@xyflow/react';
import '@xyflow/react/dist/style.css';
import type { SchemaNamespace } from '@/types/api';
import {
  buildLayout,
  HEADER_HEIGHT,
  MAX_NODE_HEIGHT,
  NODE_WIDTH,
  type TableNodeData,
} from './erDiagramLayout';

interface ErDiagramProps {
  schemas: SchemaNamespace[];
  helpText?: string;
}

function TableNode({
  id,
  data,
  height = HEADER_HEIGHT,
  positionAbsoluteX,
  positionAbsoluteY,
}: NodeProps<Node<TableNodeData>>) {
  const isSelected = data.selectedNodeId === id;
  const { getZoom, setCenter } = useReactFlow();
  return (
    <div
      className="u-text-xs u-rounded u-bg u-overflow-hidden u-pointer" style={{ width: NODE_WIDTH, border: `1px solid ${isSelected ? 'var(--accent)' : 'var(--border)'}`, boxShadow: isSelected
          ? '0 0 0 2px var(--accent-bg-hover)'
          : '0 1px 2px rgba(0,0,0,0.04)' }}
    >
      <Handle type="target" position={Position.Left} style={{ background: 'var(--border)' }} />
      <Handle type="source" position={Position.Right} style={{ background: 'var(--border)' }} />
      {/* No handler of its own: its click reaches `onNodeClick`, as one anywhere on the table does. */}
      <button
        type="button"
        aria-pressed={isSelected}
        onFocus={(event) => {
          // Tab can reach a table that is outside the visible part of the diagram.
          if (!event.currentTarget.matches(':focus-visible')) return;
          void setCenter(positionAbsoluteX + NODE_WIDTH / 2, positionAbsoluteY + height / 2, {
            zoom: getZoom(),
          });
        }}
        className="af-disclosure u-block u-fw-600 u-mono u-text-xs u-py-2 u-px-3 u-bg-sunken u-border-b u-nowrap u-overflow-hidden u-ellipsis"
        title={`${data.schema}.${data.table}`}
      >
        <span className="muted u-fw-400">{data.schema}.</span>
        {data.table}
      </button>
      <div style={{ maxHeight: MAX_NODE_HEIGHT - HEADER_HEIGHT, overflowY: 'auto' }}>
        {data.columns.map((c) => (
          <div
            key={c.name}
            className="u-flex u-justify-between u-gap-2 u-mono" style={{ padding: '3px 12px', borderBottom: '1px solid var(--border-faint, transparent)' }}
            title={`${c.name} · ${c.type}`}
          >
            <span className="u-min-w-0 u-nowrap u-overflow-hidden u-ellipsis">
              {c.primary_key && (
                <span
                  className="muted u-text-2xs u-fw-600 u-mr-2"
                >
                  {data.pkLabel}
                </span>
              )}
              {c.name}
            </span>
            <span className="muted u-text-2xs u-min-w-0 u-nowrap u-overflow-hidden u-ellipsis">{c.type}</span>
          </div>
        ))}
      </div>
    </div>
  );
}

const nodeTypes: NodeTypes = { table: TableNode };

export function ErDiagram({ schemas, helpText }: ErDiagramProps) {
  const { t } = useTranslation();
  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null);

  const pkLabel = t('datasources.settings.er_diagram_node_pk');
  const fkLabelTemplate = useCallback(
    (from: string, to: string) =>
      t('datasources.settings.er_diagram_fk_label', { from, to }),
    [t],
  );

  const { nodes, edges } = useMemo(
    () => buildLayout(schemas, selectedNodeId, pkLabel, fkLabelTemplate),
    [schemas, selectedNodeId, pkLabel, fkLabelTemplate],
  );

  return (
    <div
      className="u-w-full u-border u-rounded-md" style={{ height: 560 }}
    >
      <ReactFlow
        nodes={nodes}
        edges={edges}
        nodeTypes={nodeTypes}
        nodesDraggable={false}
        nodesConnectable={false}
        // The button in each table takes the focus; the node around it would be a second stop.
        nodesFocusable={false}
        edgesFocusable={false}
        elementsSelectable
        fitView
        proOptions={{ hideAttribution: true }}
        onNodeClick={(_, node) =>
          setSelectedNodeId((current) => (current === node.id ? null : node.id))
        }
        onPaneClick={() => setSelectedNodeId(null)}
      >
        <Background gap={16} />
        <Controls showInteractive={false} />
      </ReactFlow>
      {helpText && (
        <div
          className="muted u-text-2xs u-border-t u-py-2 u-px-3"
        >
          {helpText}
        </div>
      )}
    </div>
  );
}
