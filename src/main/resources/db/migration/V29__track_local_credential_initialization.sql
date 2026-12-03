CREATE TABLE local_integration_seed (
    singleton boolean PRIMARY KEY CHECK (singleton),
    company_id bigint REFERENCES companies(id) ON DELETE SET NULL
);
