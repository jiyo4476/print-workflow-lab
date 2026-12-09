/* Reads the app's API for the specs: the seeded jobs by input file name, and their documents. */
import { expect } from '@playwright/test';

export async function allJobs(request) {
  const response = await request.get('/api/jobs');
  expect(response.ok(), `GET /api/jobs: ${response.status()}`).toBe(true);
  return response.json();
}

export async function job(request, id) {
  const response = await request.get(`/api/jobs/${encodeURIComponent(id)}`);
  expect(response.ok(), `GET /api/jobs/${id}: ${response.status()}`).toBe(true);
  return response.json();
}

/** The seeded jobs (not reprints), keyed by their input file name. */
export async function seededJobs(request) {
  const byFile = {};
  for (const j of await allJobs(request)) {
    if (!j.properties.parentJobId) byFile[j.properties.inputFileName] = j;
  }
  return byFile;
}

export async function documentsOf(request, jobId) {
  const response = await request.get(`/api/jobs/${encodeURIComponent(jobId)}/documents`);
  expect(response.ok(), `GET documents of ${jobId}: ${response.status()}`).toBe(true);
  const body = await response.json();
  return Array.isArray(body) ? body : body.documents;
}
