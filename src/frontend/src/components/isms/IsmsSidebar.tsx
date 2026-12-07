import React, { useEffect, useState } from 'react';
import { ISMS_NAV, activeIsmsHref } from './ismsNav';

// Same #sidebar element and classes as the operations rail so the layout CSS applies unchanged.
const IsmsSidebar = () => {
    const [active, setActive] = useState<string | null>(null);

    useEffect(() => {
        setActive(activeIsmsHref(window.location.pathname));
    }, []);

    return (
        <nav id="sidebar" className="bg-light border-end">
            <div className="sidebar-header p-3">
                <h3> </h3>
            </div>
            <ul className="list-unstyled components p-2">
                <li>
                    <div className="sidebar-section-header d-flex align-items-center">
                        <i className="bi bi-shield-lock me-2"></i>
                        ISMS
                    </div>
                    {ISMS_NAV.map((group) => (
                        <React.Fragment key={group.key}>
                            <ul className="list-unstyled ps-2 mb-0">
                                <li className="sidebar-subsection-header">{group.label}</li>
                                {group.items.map((item) => (
                                    <li key={item.href}>
                                        <a
                                            href={item.href}
                                            className={'d-flex align-items-center p-2 text-dark text-decoration-none rounded hover-bg-secondary' + (item.href === active ? ' sidebar-item-active' : '')}
                                            aria-current={item.href === active ? 'page' : undefined}
                                        >
                                            <i className={`bi ${item.icon} me-2`}></i> {item.label}
                                        </a>
                                    </li>
                                ))}
                            </ul>
                        </React.Fragment>
                    ))}
                    <ul className="list-unstyled ps-2 mt-3">
                        <li className="sidebar-subsection-header">Navigate</li>
                        <li>
                            <a href="/" className="d-flex align-items-center p-2 text-dark text-decoration-none rounded hover-bg-secondary">
                                <i className="bi bi-arrow-left-circle me-2"></i> Back to Operations
                            </a>
                        </li>
                    </ul>
                </li>
            </ul>
        </nav>
    );
};

export default IsmsSidebar;
