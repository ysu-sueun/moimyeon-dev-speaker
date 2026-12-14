package kr.moimyeon.api;
/** Same scenarios, real shipped Node PG over HTTP, isolated H2 + injected business Clock. */
class WorkflowScenarioIT extends WorkflowScenarioTest {
    @Override boolean realGateway(){return true;}
}
