import assert from 'node:assert/strict';
import { loadDashboard, deferredAjax } from './support/dashboard-dom.mjs';

const documents = [
  { id: 7, jobId: 'job-1', sequence: 7, queue: 'exceptions', properties: { zip: 'ABC' } },
  { id: 9, jobId: 'job-2', sequence: 1, queue: 'exceptions', properties: { zip: '0' } },
];

function open(hash = '#exceptions') {
  const ajax = deferredAjax();
  const window = loadDashboard({ ajax, url: 'http://localhost/' + hash });
  const app = new window.PrintLab.DashboardApp({ confirm: () => true });
  app.start();
  const $ = (selector) => window.document.querySelector(selector);
  const listRequests = () => ajax.requests.filter((r) => r.url.startsWith('api/documents?'));
  const last = () => listRequests().at(-1);
  return { window, app, ajax, $, listRequests, last };
}

describe('exceptions', () => {
  it('requestsExceptionsQueueWithPaging', () => {
    const page = open();
    assert.equal(page.last().url, 'api/documents?queue=exceptions&limit=50&offset=0');
    page.last().respond(documents, { 'X-Total-Count': '51' });
    assert.match(page.$('.search-summary').textContent, /Showing 1–50 of 51/);
    assert.equal(page.window.document.querySelectorAll('.document-row').length, 2);

    page.$('.page-next').click();

    assert.equal(page.window.location.hash, '#exceptions?offset=50');
    assert.equal(page.last().url, 'api/documents?queue=exceptions&limit=50&offset=50');
    page.last().respond(documents.slice(1), { 'X-Total-Count': '51' });
    page.$('.page-prev').click();
    assert.equal(page.window.location.hash, '#exceptions');
    assert.equal(page.last().url, 'api/documents?queue=exceptions&limit=50&offset=0');
  });

  it('listsExceptionsAcrossJobsUnderItsOwnNavLink', () => {
    const page = open();
    page.last().respond(documents, { 'X-Total-Count': '2' });

    const link = page.$('.shell-nav a[data-section="exceptions"]');
    assert.equal(link.getAttribute('href'), '#exceptions');
    assert.equal(link.getAttribute('aria-current'), 'page');
    assert.equal(page.$('.search h2').textContent, 'Exceptions');
    assert.equal(page.$('.search-form'), null);
    assert.match(page.window.document.title, /Exceptions/);
    const jobs = [...page.window.document.querySelectorAll('.document-row a[href^="#jobs/"]')];
    assert.deepEqual(jobs.map((a) => a.textContent), ['job-1', 'job-2']);

    page.$('.select-document[value="7"]').click();
    assert.equal(page.$('.select-document[value="9"]').disabled, true);
    assert.equal(page.$('.reprint').disabled, false);
  });

  it('saysWhenThereAreNoExceptions', () => {
    const page = open();

    page.last().respond([], { 'X-Total-Count': '0' });

    assert.match(page.$('.document-list').textContent, /No documents are in exceptions/);
    assert.equal(page.$('.reprint-bar'), null);
  });

  it('aFailedLoadCanBeRetried', () => {
    const page = open();
    page.last().fail(503);
    assert.match(page.$('.error-state').textContent, /HTTP 503/);

    page.$('.error-state .retry').click();

    assert.equal(page.listRequests().length, 2);
    page.last().respond(documents, { 'X-Total-Count': '2' });
    assert.equal(page.$('.error-state'), null);
  });
});
