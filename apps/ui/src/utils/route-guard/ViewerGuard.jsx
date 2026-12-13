import { useEffect } from 'react';

import PropTypes from 'prop-types';
import { useLocation, useNavigate } from 'react-router-dom';

import useAuth from '../../hooks/useAuth';

import { isExternalViewer } from './helpers/helpers';

/**
 * Guest guard for routes having no auth required
 * @param {PropTypes.node} children children element/node
 */

const ViewerGuard = ({ children }) => {
  const { isLoggedIn } = useAuth();
  const navigate = useNavigate();
  const location = useLocation();

  useEffect(() => {
    if (isExternalViewer()) {
      // Keep search + hash: the page-view ping reads utm_source from the
      // query string after this redirect (#189 QR print-campaign tag).
      navigate({ pathname: '/remote-falcon', search: location.search, hash: location.hash }, { replace: true });
    }
  }, [isLoggedIn, navigate]);

  return children;
};

ViewerGuard.propTypes = {
  children: PropTypes.node
};

export default ViewerGuard;
