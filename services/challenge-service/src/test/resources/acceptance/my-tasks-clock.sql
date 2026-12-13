-- Install before Liquibase so that the DEFAULT now() on a new operation and
-- the explicit now() for its first attempt use the same test time.
CREATE TABLE public.my_tasks_test_clock (instant timestamptz NOT NULL);
INSERT INTO public.my_tasks_test_clock VALUES ('2026-12-10T14:05:00Z');

CREATE FUNCTION public.now() RETURNS timestamptz LANGUAGE sql STABLE
AS 'SELECT instant FROM public.my_tasks_test_clock';
