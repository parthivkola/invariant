import type { Issue } from './api';

export type Testbed = {
  seedVersion?: string;
  dependencyVersion?: string;
  settingsVersion?: string;
  concurrency?: number;
  isolationConfirmed?: boolean;
  resetConfirmed?: boolean;
};
export type Agent = {
  id: string;
  name: string;
  state: string;
  lastSeenAt: string | null;
  runId: string | null;
  agentVersion: string | null;
  environmentIds: string[];
  readiness: { environmentId: string; state: string; reasonCode?: string }[];
};
export type Baseline = {
  id: string;
  name: string | null;
  captureRunId: string;
  approvalStatus: 'DRAFT' | 'APPROVED' | 'RETIRED';
  environmentId: string;
  environmentVersion: number;
  commitSha: string;
  createdAt: string;
  testbed: Testbed;
  caseCount: number;
  mandatoryEvidenceComplete: boolean;
  previousBaselineId: string | null;
  approvedAt: string | null;
  approvedBy: string | null;
  rationale: string | null;
};
export type Latency = {
  status: string;
  baselineSampleCount: number;
  candidateSampleCount: number;
  baselineMedianMs?: number;
  candidateMedianMs?: number;
  baselineP95Ms?: number;
  candidateP95Ms?: number;
  deltaPercent?: number;
  comparableCaseCount?: number;
};
export type Run = {
  id: string;
  mode: 'CAPTURE' | 'REPLAY';
  status: 'QUEUED' | 'RUNNING' | 'COMPLETED' | 'ERROR';
  verdict: 'PASS' | 'FAIL' | 'INCONCLUSIVE' | 'ERROR' | null;
  createdAt: string;
  deadlineAt: string;
  completedAt: string | null;
  baselineId: string;
  environmentId: string;
  environmentVersion: number;
  commitSha: string;
  testbed: Testbed;
  reasonCode: string | null;
  latency: Latency;
  measureLatency?: boolean;
  progress: {
    cases: { total: number; completed: number; successful: number; errored: number };
    tasks: { total: number; pending: number; running: number; succeeded: number; retryWait: number; terminalError: number };
  };
  agents: { id: string; lastSeenAt: string | null; state: string; activeLeases: number }[];
};
export type Observation = {
  status: number;
  headers: Record<string, string[]>;
  bodyState: string;
  body?: unknown;
  elapsedMs: number;
  redactedPaths?: string[];
  redactedHeaders?: string[];
};
export type Finding = { id: string; finding: {
  ruleId: string; severity: string; pointer: string; reason: string; expected?: unknown; actual?: unknown;
} };
export type Result = {
  id: string;
  runId: string;
  baselineId?: string;
  name: string;
  testCaseId: string;
  fixtureRevisionId: string;
  comparisonPolicyRevisionId: string;
  redactionPolicyRevisionId: string;
  comparisonPolicy?: unknown;
  mandatory: boolean;
  state: string;
  verdict?: string;
  schemaSource: string;
  schema?: unknown;
  evidenceState: string;
  evidenceComplete?: boolean;
  evidenceIssues?: Issue[];
  baselineObservation?: Observation;
  runObservation?: Observation;
  observedTestbed?: Testbed;
  baselineTestbed?: Testbed;
  findings: Finding[];
  latency?: Latency;
  diagnosisStatus?: string;
  attempts: { taskId: string; sampleIndex: number; attemptNumber: number; state?: string; source: string; agentId?: string;
    leaseVersion?: number; correlationId: string; startedAt: string; durationMs?: number; completedAt?: string;
    reasonCode?: string; requestState?: string }[];
};
export type Review = {
  id: string; disposition: string; rationale: string; reviewerId: string; createdAt: string;
  findingId?: string; baselineId?: string; runId?: string;
  fixtureRevisionId?: string; comparisonPolicyRevisionId?: string; redactionPolicyRevisionId?: string;
};
export type Overview = {
  latestReplay: Run | null;
  verdictCounts: { passCount: number; failCount: number; errorCount: number; inconclusiveCount: number };
  blockingFindingCount: number;
};
export const activeRun = (run?: Run) => run?.status === 'QUEUED' || run?.status === 'RUNNING';
