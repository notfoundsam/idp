-- The local environment has no IAM, so every role logs in with its own name as the password.
ALTER ROLE app_runtime PASSWORD 'app_runtime';
ALTER ROLE worker_runtime PASSWORD 'worker_runtime';
ALTER ROLE ops_runtime PASSWORD 'ops_runtime';
ALTER ROLE provisioner PASSWORD 'provisioner';
