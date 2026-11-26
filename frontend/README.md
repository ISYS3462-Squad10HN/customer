# frontend

Customer Portal React application (frontend level: Ultimo — headless components).

- **Layer rules at all levels (FE-L01…L05):** identifiable UI, hook, and service layers; UI renders and obtains behavior/data through hooks; hooks coordinate state access and service calls; backend communication is encapsulated in the service layer; global state, when used, lives in a separate state-management layer accessed through hooks.
- **Headless components (FE-U01/U02):** at least two common UI elements and two business components implemented headless, sharing templates or actions with presentation customized per page context; reusable behavior separated from page-specific rendering while preserving UI/hook/service boundaries.
- **Component organization (FE-M01…M03 base):** reusable components packaged with their presentation, subcomponents, service calls, handlers, and CSS in separate files.
- **Architecture decision:** recorded in `docs/decisions/` when the frontend stack details are fixed at design stage.
