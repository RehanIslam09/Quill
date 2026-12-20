"use client";

import { useMemo } from "react";
import {
  Background,
  Controls,
  Handle,
  MarkerType,
  Position,
  ReactFlow,
  type Edge,
  type Node,
  type NodeProps,
} from "@xyflow/react";
import "@xyflow/react/dist/style.css";
import { cn } from "@/lib/utils/cn";
import type { DependencyEdge, DependencyNode, GraphNodeRole } from "@/types/quill";

interface SymbolNodeData extends Record<string, unknown> {
  symbol: DependencyNode;
  selected: boolean;
}

const ROLE_ACCENT: Record<GraphNodeRole, { dot: string; badge: string; label: string }> = {
  CHANGED: {
    dot: "bg-[#0A84FF]",
    badge: "bg-[#0A84FF]/15 text-[#0A84FF]",
    label: "CHANGED",
  },
  IMPACTED: {
    dot: "bg-[#FFD60A]",
    badge: "bg-[#FFD60A]/15 text-[#FFD60A]",
    label: "IMPACTED",
  },
  BREAKING: {
    dot: "bg-[#FF453A]",
    badge: "bg-[#FF453A]/15 text-[#FF453A]",
    label: "BREAKING",
  },
  TEST: {
    dot: "bg-[#30D158]",
    badge: "bg-[#30D158]/15 text-[#30D158]",
    label: "TEST",
  },
};

function SymbolGlassNode({ data }: NodeProps<Node<SymbolNodeData>>) {
  const { symbol, selected } = data;
  const style = ROLE_ACCENT[symbol.role];

  return (
    <div
      className={cn(
        "quill-glass min-w-[220px] rounded-[18px] px-4 py-3 text-left transition-all duration-150",
        selected ? "ring-1 ring-[#0A84FF]" : ""
      )}
    >
      <Handle type="target" position={Position.Left} className="!bg-[#6E6E73]" />
      <div className="flex items-center justify-between gap-2">
        <span className="inline-flex items-center gap-1.5 font-mono text-[10px] text-[#A1A1A6]">
          <span className={cn("h-2 w-2 rounded-full", style.dot)} />
          {symbol.hopDistance === 0 ? "Origin" : `Hop ${symbol.hopDistance}`}
        </span>
        <span className={cn("rounded-full px-2 py-0.5 font-mono text-[10px]", style.badge)}>
          {style.label}
        </span>
      </div>
      <div className="mt-1.5 font-mono text-xs font-medium text-[#F5F5F7]">
        {symbol.symbolName}
      </div>
      <div className="mt-0.5 truncate font-mono text-[10px] text-[#6E6E73]">
        {symbol.lineRange}
      </div>
      <Handle type="source" position={Position.Right} className="!bg-[#6E6E73]" />
    </div>
  );
}

const NODE_TYPES = { symbolNode: SymbolGlassNode };

const DEFAULT_POSITIONS: Record<string, { x: number; y: number }> = {
  "node-checkout-controller": { x: 20, y: 70 },
  "node-order-service-test": { x: 20, y: 230 },
  "node-order-checkout": { x: 310, y: 150 },
  "node-payment-authorize": { x: 610, y: 70 },
  "node-inventory-reserve": { x: 610, y: 230 },
};

export function BlastRadiusGraph({
  nodes,
  edges,
  selectedNodeId,
  onSelectNode,
}: {
  nodes: DependencyNode[];
  edges: DependencyEdge[];
  selectedNodeId: string | null;
  onSelectNode: (node: DependencyNode) => void;
}) {
  const flowNodes: Node<SymbolNodeData>[] = useMemo(
    () =>
      nodes.map((node, idx) => ({
        id: node.id,
        type: "symbolNode",
        position: DEFAULT_POSITIONS[node.id] ?? { x: (idx % 3) * 280, y: Math.floor(idx / 3) * 140 },
        data: {
          symbol: node,
          selected: node.id === selectedNodeId,
        },
      })),
    [nodes, selectedNodeId]
  );

  const flowEdges: Edge[] = useMemo(
    () =>
      edges.map((edge) => ({
        id: edge.id,
        source: edge.source,
        target: edge.target,
        label: edge.edgeType,
        animated: true,
        markerEnd: {
          type: MarkerType.ArrowClosed,
          color: edge.breaking ? "#FF453A" : "#0A84FF",
        },
        style: {
          stroke: edge.breaking ? "#FF453A" : edge.edgeType === "TESTS" ? "#30D158" : "#0A84FF",
          strokeWidth: edge.breaking ? 2 : 1.5,
        },
        labelStyle: {
          fill: "#A1A1A6",
          fontSize: 10,
          fontFamily: "var(--font-geist-mono)",
        },
        labelBgStyle: {
          fill: "#0A0A0C",
          fillOpacity: 0.9,
        },
      })),
    [edges]
  );

  return (
    <div className="h-[440px] w-full overflow-hidden rounded-[22px] bg-[#0A0A0C] ring-1 ring-white/[0.08]">
      <ReactFlow
        nodes={flowNodes}
        edges={flowEdges}
        nodeTypes={NODE_TYPES}
        fitView
        onNodeClick={(_, flowNode) => {
          const matched = nodes.find((n) => n.id === flowNode.id);
          if (matched) {
            onSelectNode(matched);
          }
        }}
      >
        <Background color="rgba(255,255,255,0.06)" gap={24} />
        <Controls showInteractive={false} />
      </ReactFlow>
    </div>
  );
}
